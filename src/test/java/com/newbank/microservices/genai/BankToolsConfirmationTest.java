package com.newbank.microservices.genai;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.Map;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import com.newbank.microservices.genai.dto.AccountDetails;
import com.newbank.microservices.genai.dto.AccountRequest;
import com.newbank.microservices.genai.dto.AccountType;
import com.newbank.microservices.genai.dto.CustomerDetails;
import com.newbank.microservices.genai.dto.CustomerRequest;
import com.newbank.microservices.genai.dto.TransactionDetails;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * #3 + #13: constraints on the DTOs are enforced, Maker-Checker confirmations
 * are bound to action type + payload digest + TTL, and writes without explicit
 * matching confirmation are refused before touching any downstream service.
 */
class BankToolsConfirmationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void invalidCustomerRequest_rejected() {
        var bad = new CustomerRequest("", "Lovelace", "addr", "city", "not-a-phone");
        assertThat(validator.validate(bad)).isNotEmpty();
    }

    @Test
    void validCustomerRequest_passes() {
        var ok = new CustomerRequest("Ada", "Lovelace", "123 Main", "London", "0712345678");
        assertThat(validator.validate(ok)).isEmpty();
    }

    @Test
    void invalidAccountRequest_rejected() {
        var bad = new AccountRequest(0, null, "", 0);
        assertThat(validator.validate(bad)).isNotEmpty();
    }

    @Test
    void outOfRangeAccountType_rejected() {
        var bad = new AccountRequest(0, new Date(), "Checking", 9);
        assertThat(validator.validate(bad)).isNotEmpty();
    }

    @Test
    void unconfirmedCustomerWrite_refusedWithoutDownstreamCall() {
        var data = mock(AIDataProvider.class);
        var tools = new BankTools(data, new ToolConfirmationService());
        var ctx = new ToolContext(Map.of("conversationId", "conv-1", "confirmed", false));

        assertThatThrownBy(() -> tools.addCustomerToBank(
                new CustomerRequest("A", "B", "addr", "city", "0712345678"), ctx))
            .isInstanceOf(BankTools.ConfirmationRequiredException.class);
        verifyNoInteractions(data);
    }

    @Test
    void unconfirmedAccountWrite_refusedWithoutDownstreamCall() {
        var data = mock(AIDataProvider.class);
        var tools = new BankTools(data, new ToolConfirmationService());
        var ctx = new ToolContext(Map.of("conversationId", "conv-1", "confirmed", false));

        assertThatThrownBy(() -> tools.addAccountToCustomer(1,
                new AccountRequest(1, new Date(), "Main", 1), ctx))
            .isInstanceOf(BankTools.ConfirmationRequiredException.class);
        verifyNoInteractions(data);
    }

    @Test
    void proposeThenConfirmAccountCreation_succeedsAndRecordsAuditAndMetrics() {
        var data = mock(AIDataProvider.class);
        var metrics = new ModelMetrics(new SimpleMeterRegistry());
        var audit = new AuditService();
        var confirmations = new ToolConfirmationService();
        var tools = new BankTools(data, confirmations, metrics, audit);

        var req = new AccountRequest(0, new Date(1700000000000L), "Emergency Reserve", 2);
        var proposeCtx = new ToolContext(Map.of("conversationId", "u1::c1", "userId", "u1", "confirmed", false));
        String proposal = tools.proposeAccountToCustomer(42, req, proposeCtx);
        assertThat(proposal).contains("token=");
        assertThat(confirmations.hasPending("u1::c1")).isTrue();

        when(data.addAccountToCustomer(eq(42), any())).thenReturn(
            new AccountDetails(99, "Emergency Reserve", "2023-11-14", new AccountType("savings"), List.of()));

        var confirmCtx = new ToolContext(Map.of("conversationId", "u1::c1", "userId", "u1", "confirmed", true));
        AccountDetails created = tools.addAccountToCustomer(42, req, confirmCtx);

        assertThat(created.id()).isEqualTo(99);
        assertThat(confirmations.hasPending("u1::c1")).isFalse();
        assertThat(audit.recent(5)).extracting(AuditService.AuditEvent::action)
            .contains("TOOL_EXECUTED", "TOOL_PROPOSED");
    }

    @Test
    void tamperedPayloadOnConfirm_rejectedWithoutDownstreamCall() {
        var data = mock(AIDataProvider.class);
        var tools = new BankTools(data, new ToolConfirmationService());
        var proposeReq = new CustomerRequest("Ada", "Lovelace", "123 Main", "London", "0712345678");
        var tamperedReq = new CustomerRequest("Mallory", "Evil", "999 Bad", "London", "0712345678");

        tools.proposeCustomerToBank(proposeReq,
            new ToolContext(Map.of("conversationId", "u1::c1", "userId", "u1", "confirmed", false)));

        assertThatThrownBy(() -> tools.addCustomerToBank(tamperedReq,
                new ToolContext(Map.of("conversationId", "u1::c1", "userId", "u1", "confirmed", true))))
            .isInstanceOf(BankTools.ConfirmationRequiredException.class);
        verifyNoInteractions(data);
    }

    @Test
    void actionTypeMismatchOnConfirm_rejectedWithoutDownstreamCall() {
        var data = mock(AIDataProvider.class);
        var tools = new BankTools(data, new ToolConfirmationService());
        tools.proposeCustomerToBank(
            new CustomerRequest("Ada", "Lovelace", "123 Main", "London", "0712345678"),
            new ToolContext(Map.of("conversationId", "u1::c1", "userId", "u1", "confirmed", false)));

        assertThatThrownBy(() -> tools.addAccountToCustomer(1,
                new AccountRequest(0, new Date(), "Checking", 1),
                new ToolContext(Map.of("conversationId", "u1::c1", "userId", "u1", "confirmed", true))))
            .isInstanceOf(BankTools.ConfirmationRequiredException.class);
        verifyNoInteractions(data);
    }

    @Test
    void expiredConfirmation_rejected() throws Exception {
        var confirmations = new ToolConfirmationService(Duration.ofMillis(10));
        confirmations.propose("conv-exp", ToolConfirmationService.ACTION_CREATE_CUSTOMER, "abc", "summary");
        Thread.sleep(25);
        assertThat(confirmations.hasPending("conv-exp")).isFalse();
        assertThat(confirmations.verifyAndConsume("conv-exp", ToolConfirmationService.ACTION_CREATE_CUSTOMER, "abc"))
            .isFalse();
    }

    @Test
    void getAccountTransactions_delegatesToProvider() {
        var data = mock(AIDataProvider.class);
        when(data.getAccountTransactions(10, 20))
            .thenReturn(List.of(new TransactionDetails(1, 20, "2026-01-01", "Salary deposit")));
        var tools = new BankTools(data, new ToolConfirmationService());

        var txns = tools.getAccountTransactions(10, 20);
        assertThat(txns).hasSize(1);
        assertThat(txns.get(0).description()).isEqualTo("Salary deposit");
        verify(data).getAccountTransactions(10, 20);
    }
}
