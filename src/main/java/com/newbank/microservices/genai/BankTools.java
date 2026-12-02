package com.newbank.microservices.genai;

import java.text.SimpleDateFormat;
import java.util.List;
import java.util.TimeZone;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;
import tools.jackson.core.JacksonException;
import org.springframework.validation.annotation.Validated;
import tools.jackson.core.JacksonException;

import com.newbank.microservices.genai.dto.AccountDetails;
import com.newbank.microservices.genai.dto.AccountRequest;
import com.newbank.microservices.genai.dto.Advisor;
import com.newbank.microservices.genai.dto.CustomerDetails;
import com.newbank.microservices.genai.dto.CustomerRequest;
import com.newbank.microservices.genai.dto.TransactionDetails;

/**
 * #3: writes are role-restricted, validated with {@code @Valid}, and
 * confirmation-gated via Maker-Checker — the model may only PROPOSE a mutation
 * with a canonical payload digest; execution requires explicit user confirmation
 * ({@code confirmWrites=true}) matching the exact proposed action and payload.
 * #15: logs carry ids/flags only, never customer PII.
 */
@Component
@Validated
public class BankTools {
@Validated
public class BankTools {

    private static final Logger LOG = LoggerFactory.getLogger(BankTools.class);

    private final AIDataProvider bankAiProvider;
    private final ToolConfirmationService confirmations;
    private final ModelMetrics metrics;
    private final AuditService auditService;

    BankTools(AIDataProvider bankAiProvider, ToolConfirmationService confirmations) {
        this(bankAiProvider, confirmations, null, null);
    }

    @Autowired
    BankTools(AIDataProvider bankAiProvider, ToolConfirmationService confirmations,
            ModelMetrics metrics, AuditService auditService) {
        this.bankAiProvider = bankAiProvider;
        this.confirmations = confirmations;
        this.metrics = metrics;
        this.auditService = auditService;
    }

    private static String conversationOf(ToolContext ctx) {
        if (ctx == null || ctx.getContext() == null) {
            return "unknown";
        }
        Object conv = ctx.getContext().get("conversationId");
        return conv == null ? "unknown" : String.valueOf(conv);
    }

    private static String userOf(ToolContext ctx) {
        if (ctx == null || ctx.getContext() == null) {
            return "unknown";
        }
        Object user = ctx.getContext().get("userId");
        return user == null ? "unknown" : String.valueOf(user);
    }

    private static boolean confirmedOf(ToolContext ctx) {
        if (ctx == null || ctx.getContext() == null) {
            return false;
        }
        return Boolean.TRUE.equals(ctx.getContext().get("confirmed"));
    }

    @Tool(description = "List the customers in the bank system")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    public List<CustomerDetails> listCustomers() {
        LOG.info("listCustomers()");
        try {
            List<CustomerDetails> result = bankAiProvider.getAllCustomers();
            recordToolOk("listCustomers");
            return result;
        }
        catch (RuntimeException e) {
            recordToolFail("listCustomers");
            throw e;
        }
    }

    @Tool(description = "Get details for a specific customer by customerId")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    public CustomerDetails getCustomerById(@Min(1) @ToolParam(description = "Customer identifier") int customerId) {
        LOG.info("getCustomerById() customerId={}", customerId);
        try {
            CustomerDetails result = bankAiProvider.getCustomerById(customerId);
            recordToolOk("getCustomerById");
            return result;
        }
        catch (RuntimeException e) {
            recordToolFail("getCustomerById");
            throw e;
        }
    }

    @Tool(description = "Propose adding a new customer to the bank. Does NOT create anything; ask the user to confirm first.")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    public String proposeCustomerToBank(@Valid CustomerRequest customerRequest, ToolContext ctx) {
        String conv = conversationOf(ctx);
        String user = userOf(ctx);
        LOG.info("proposeCustomerToBank() conversation={}", conv);
        String digest = customerDigest(customerRequest);
        String summary = "Create customer " + customerRequest.firstName() + " " + customerRequest.lastName()
            + " in " + customerRequest.city();
        var pending = confirmations.propose(conv, ToolConfirmationService.ACTION_CREATE_CUSTOMER, digest, summary);
        recordAudit("TOOL_PROPOSED", user, conv, "Customer", "pending", "PROPOSED", summary);
        recordToolOk("proposeCustomerToBank");
        return "Proposed customer creation. Ask the user to confirm before proceeding. token=" + pending.token();
    }

    @Tool(description = "Add a new customer to the bank. Only runs after proposeCustomerToBank plus explicit user confirmation.")
    @PreAuthorize("hasAnyRole('ADMIN','ADVISOR')")
    public CustomerDetails addCustomerToBank(@Valid CustomerRequest customerRequest, ToolContext ctx) {
        String conv = conversationOf(ctx);
        String user = userOf(ctx);
        String digest = customerDigest(customerRequest);
        if (!confirmedOf(ctx)
                || !confirmations.verifyAndConsume(conv, ToolConfirmationService.ACTION_CREATE_CUSTOMER, digest)) {
            LOG.warn("addCustomerToBank() refused without matching confirmation conversation={}", conv);
            recordAudit("TOOL_DENIED", user, conv, "Customer", "-", "DENIED",
                "Missing or mismatched Maker-Checker confirmation");
            recordToolFail("addCustomerToBank");
            throw new ConfirmationRequiredException(
                "Customer creation requires explicit confirmation matching the proposed details. Call proposeCustomerToBank first.");
        }
        LOG.info("addCustomerToBank() conversation={}", conv);
        try {
            CustomerDetails created = bankAiProvider.addCustomerToBank(customerRequest);
            recordAudit("TOOL_EXECUTED", user, conv, "Customer",
                created == null ? "-" : String.valueOf(created.id()), "SUCCESS", "Customer onboarded");
            recordToolOk("addCustomerToBank");
            return created;
        }
        catch (RuntimeException e) {
            recordAudit("TOOL_EXECUTED", user, conv, "Customer", "-", "FAILURE", e.getMessage());
            recordToolFail("addCustomerToBank");
            throw e;
        }
    }

    @Tool(description = "List all accounts belonging to a customer")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    public List<AccountDetails> getCustomerAccounts(@Min(1) @ToolParam(description = "Customer identifier") int customerId) {
        LOG.info("getCustomerAccounts() customerId={}", customerId);
        try {
            List<AccountDetails> accounts = bankAiProvider.getCustomerAccounts(customerId);
            recordToolOk("getCustomerAccounts");
            return accounts;
        }
        catch (RuntimeException e) {
            recordToolFail("getCustomerAccounts");
            throw e;
        }
    }

    @Tool(description = "Propose opening a new bank account for an existing customer. Allowed typeId: 1=checking, 2=savings, 3=credit, 4=investment, 5=loan. Does NOT create anything; ask the user to confirm first.")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    public String proposeAccountToCustomer(@Min(1) @ToolParam(description = "Customer identifier") int customerId,
            @Valid AccountRequest accountRequest, ToolContext ctx) {
        String conv = conversationOf(ctx);
        String user = userOf(ctx);
        LOG.info("proposeAccountToCustomer() customerId={} conversation={}", customerId, conv);
        String digest = accountDigest(customerId, accountRequest);
        String summary = "Open typeId=" + accountRequest.typeId() + " account '" + accountRequest.name()
            + "' for customerId=" + customerId;
        var pending = confirmations.propose(conv, ToolConfirmationService.ACTION_CREATE_ACCOUNT, digest, summary);
        recordAudit("TOOL_PROPOSED", user, conv, "Account", String.valueOf(customerId), "PROPOSED", summary);
        recordToolOk("proposeAccountToCustomer");
        return "Proposed account creation for customerId=" + customerId
            + ". Ask the user to confirm before proceeding. token=" + pending.token();
    }

    @Tool(description = "Add an account to a customer. Allowed account type IDs are 1=checking, 2=savings, 3=credit, 4=investment, 5=loan. Only runs after proposeAccountToCustomer plus explicit user confirmation.")
    @PreAuthorize("hasAnyRole('ADMIN','ADVISOR')")
    public AccountDetails addAccountToCustomer(@Min(1) @ToolParam(description = "Customer identifier") int customerId,
            @Valid AccountRequest accountRequest, ToolContext ctx) {
        String conv = conversationOf(ctx);
        String user = userOf(ctx);
        String digest = accountDigest(customerId, accountRequest);
        if (!confirmedOf(ctx)
                || !confirmations.verifyAndConsume(conv, ToolConfirmationService.ACTION_CREATE_ACCOUNT, digest)) {
            LOG.warn("addAccountToCustomer() refused without matching confirmation conversation={}", conv);
            recordAudit("TOOL_DENIED", user, conv, "Account", String.valueOf(customerId), "DENIED",
                "Missing or mismatched Maker-Checker confirmation");
            recordToolFail("addAccountToCustomer");
            throw new ConfirmationRequiredException(
                "Account creation requires explicit confirmation matching the proposed details. Call proposeAccountToCustomer first.");
        }
        LOG.info("addAccountToCustomer() customerId={} conversation={}", customerId, conv);
        try {
            AccountDetails created = bankAiProvider.addAccountToCustomer(customerId, accountRequest);
            recordAudit("TOOL_EXECUTED", user, conv, "Account",
                created == null ? "-" : String.valueOf(created.id()), "SUCCESS",
                "Account opened for customerId=" + customerId);
            recordToolOk("addAccountToCustomer");
            return created;
        }
        catch (RuntimeException e) {
            recordAudit("TOOL_EXECUTED", user, conv, "Account", String.valueOf(customerId), "FAILURE", e.getMessage());
            recordToolFail("addAccountToCustomer");
            throw e;
        }
    }

    @Tool(description = "List recent transactions for a specific customer account")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    public List<TransactionDetails> getAccountTransactions(
            @Min(1) @ToolParam(description = "Customer identifier") int customerId,
            @Min(1) @ToolParam(description = "Account identifier") int accountId) {
        LOG.info("getAccountTransactions() customerId={} accountId={}", customerId, accountId);
        try {
            List<TransactionDetails> txns = bankAiProvider.getAccountTransactions(customerId, accountId);
            recordToolOk("getAccountTransactions");
            return txns;
        }
        catch (RuntimeException e) {
            recordToolFail("getAccountTransactions");
            throw e;
        }
    }

    @Tool(description = "List the advisors in the bank")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    @PreAuthorize("hasAnyRole('USER','ADMIN','ADVISOR')")
    public List<String> listAdvisors(@ToolParam(required = false) Advisor advisorRequest) {
        // #10: null is valid — provider returns a paginated list. Log a flag, not content.
        LOG.info("listAdvisors() hasCriteria={}", advisorRequest != null);
        // #10: null is valid — provider returns a paginated list. Log a flag, not content.
        LOG.info("listAdvisors() hasCriteria={}", advisorRequest != null);
        try {
            List<String> advisors = bankAiProvider.getAdvisors(advisorRequest);
            recordToolOk("listAdvisors");
            return advisors;
        }
        catch (JacksonException e) {
            LOG.error("Error processing JSON in the listAdvisors function", e);
            recordToolFail("listAdvisors");
            return List.of();
        }
        catch (RuntimeException e) {
            recordToolFail("listAdvisors");
            throw e;
        }
    }

    static String customerDigest(CustomerRequest req) {
        return ToolConfirmationService.digest(
            req.firstName() + "|" + req.lastName() + "|" + req.address() + "|" + req.city() + "|" + req.telephone());
    }

    static String accountDigest(int customerId, AccountRequest req) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd");
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        String dob = req.birthDate() == null ? "" : fmt.format(req.birthDate());
        return ToolConfirmationService.digest(
            customerId + "|" + req.id() + "|" + dob + "|" + req.name() + "|" + req.typeId());
    }

    private void recordToolOk(String toolName) {
        if (metrics != null) {
            metrics.toolOk(toolName);
        }
    }

    private void recordToolFail(String toolName) {
        if (metrics != null) {
            metrics.toolFail(toolName);
        }
    }

    private void recordAudit(String action, String user, String conv,
            String resourceType, String resourceId, String outcome, String details) {
        if (auditService != null) {
            auditService.record(action, user, conv, resourceType, resourceId, outcome, details);
        }
    }

    public static class ConfirmationRequiredException extends RuntimeException {
        public ConfirmationRequiredException(String message) {
            super(message);
        }
    }
}
