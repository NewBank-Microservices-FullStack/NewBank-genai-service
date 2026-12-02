package com.newbank.microservices.genai;

import java.util.List;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import com.newbank.microservices.genai.dto.AccountDetails;
import com.newbank.microservices.genai.dto.AccountRequest;
import com.newbank.microservices.genai.dto.Advisor;
import com.newbank.microservices.genai.dto.CustomerDetails;
import com.newbank.microservices.genai.dto.CustomerRequest;
import com.newbank.microservices.genai.dto.TransactionDetails;

/**
 * #7 + #8: downstream targets are configurable NewBank service URLs called via the
 * shared load-balanced RestClient (timeouts + correlation ID configured centrally).
 * Every call is guarded by a circuit breaker with a fallback and propagates the
 * caller identity (JWT Bearer token) downstream (#1).
 */
@Service
public class AIDataProvider {

    private final VectorStore vectorStore;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String userServiceUrl;
    private final String accountServiceUrl;
    private final String transactionServiceUrl;
    private final String advisorsUrl;

    public AIDataProvider(VectorStore vectorStore,
            RestClient.Builder loadBalancedRestClientBuilder,
            String userServiceUrl,
            String accountServiceUrl,
            String advisorsUrl) {
        this(vectorStore, loadBalancedRestClientBuilder, new ObjectMapper(),
            userServiceUrl, accountServiceUrl, "http://transaction-service", advisorsUrl);
    }

    @Autowired
    public AIDataProvider(VectorStore vectorStore,
            RestClient.Builder loadBalancedRestClientBuilder,
            ObjectMapper objectMapper,
            @Value("${newbank.genai.user-service-url:http://user-service}") String userServiceUrl,
            @Value("${newbank.genai.account-service-url:http://account-service}") String accountServiceUrl,
            @Value("${newbank.genai.transaction-service-url:http://transaction-service}") String transactionServiceUrl,
            @Value("${newbank.genai.advisors-url:http://advisors-service}") String advisorsUrl) {
        this.restClient = loadBalancedRestClientBuilder.build();
        this.vectorStore = vectorStore;
        this.objectMapper = objectMapper;
        this.userServiceUrl = userServiceUrl;
        this.accountServiceUrl = accountServiceUrl;
        this.transactionServiceUrl = transactionServiceUrl;
        this.advisorsUrl = advisorsUrl;
    }

    private RestClient.RequestBodySpec withAuth(RestClient.RequestBodySpec spec) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt.getToken().getTokenValue());
        }
        return spec;
    }

    private RestClient.RequestHeadersSpec<?> withAuthHeaders(RestClient.RequestHeadersSpec<?> spec) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt.getToken().getTokenValue());
        }
        return spec;
    }

    @CircuitBreaker(name = "userService", fallbackMethod = "allCustomersFallback")
    public List<CustomerDetails> getAllCustomers() {
        List<CustomerDetails> result = withAuthHeaders(restClient.get().uri(userServiceUrl + "/customers"))
            .retrieve()
            .body(new ParameterizedTypeReference<>() {});
        return result == null ? List.of() : result;
    }

    @SuppressWarnings("unused")
    List<CustomerDetails> allCustomersFallback(Throwable t) {
        throw new DownstreamUnavailableException("user-service unavailable", t);
    }

    @CircuitBreaker(name = "userService", fallbackMethod = "customerByIdFallback")
    public CustomerDetails getCustomerById(int customerId) {
        return withAuthHeaders(restClient.get().uri(userServiceUrl + "/customers/{id}", customerId))
            .retrieve()
            .body(CustomerDetails.class);
    }

    @SuppressWarnings("unused")
    CustomerDetails customerByIdFallback(int customerId, Throwable t) {
        throw new DownstreamUnavailableException("user-service unavailable", t);
    }

    @CircuitBreaker(name = "accountService", fallbackMethod = "customerAccountsFallback")
    public List<AccountDetails> getCustomerAccounts(int customerId) {
        List<AccountDetails> result = withAuthHeaders(
                restClient.get().uri(accountServiceUrl + "/customers/{id}/accounts", customerId))
            .retrieve()
            .body(new ParameterizedTypeReference<>() {});
        return result == null ? List.of() : result;
    }

    @SuppressWarnings("unused")
    List<AccountDetails> customerAccountsFallback(int customerId, Throwable t) {
        throw new DownstreamUnavailableException("account-service unavailable", t);
    }

    @CircuitBreaker(name = "transactionService", fallbackMethod = "transactionsFallback")
    public List<TransactionDetails> getAccountTransactions(int customerId, int accountId) {
        List<TransactionDetails> result = withAuthHeaders(
                restClient.get().uri(transactionServiceUrl + "/customers/{cid}/accounts/{aid}/transactions",
                    customerId, accountId))
            .retrieve()
            .body(new ParameterizedTypeReference<>() {});
        return result == null ? List.of() : result;
    }

    @SuppressWarnings("unused")
    List<TransactionDetails> transactionsFallback(int customerId, int accountId, Throwable t) {
        throw new DownstreamUnavailableException("transaction-service unavailable", t);
    }

    /**
     * #10: a null/blank request no longer serialises to the string "null" for vector
     * search — it returns a paginated advisor list from advisors-service instead.
     */
    @CircuitBreaker(name = "advisorsService", fallbackMethod = "advisorsFallback")
    public List<String> getAdvisors(Advisor advisorRequest) throws JacksonException {
        if (advisorRequest == null) {
            return listAdvisorsPage(0, 20);
        }
        String advisorAsJson = objectMapper.writeValueAsString(advisorRequest);

        SearchRequest request = SearchRequest.builder()
            .query(advisorAsJson)
            .topK(20)
            .topK(20)
            .build();

        List<Document> topMatches = this.vectorStore.similaritySearch(request);
        return topMatches.stream().map(Document::getFormattedContent).toList();
    }

    @SuppressWarnings("unused")
    List<String> advisorsFallback(Advisor advisorRequest, Throwable t) {
        throw new DownstreamUnavailableException("advisors-service unavailable", t);
    }

    /** #10: paginated advisor listing used when no search criteria are given. */
    @CircuitBreaker(name = "advisorsService", fallbackMethod = "advisorPageFallback")
    public List<String> listAdvisorsPage(int page, int size) {
        List<Advisor> advisors = withAuthHeaders(
                restClient.get().uri(advisorsUrl + "/advisors?page={p}&size={s}", page, size))
            .retrieve()
            .body(new ParameterizedTypeReference<List<Advisor>>() {});
        if (advisors == null) {
            return List.of();
        }
        return advisors.stream().map(a -> {
            try {
                return objectMapper.writeValueAsString(a);
            }
            catch (JacksonException e) {
                return a.toString();
            }
        }).toList();
    }

    @SuppressWarnings("unused")
    List<String> advisorPageFallback(int page, int size, Throwable t) {
        throw new DownstreamUnavailableException("advisors-service unavailable", t);
    }

    @CircuitBreaker(name = "accountService", fallbackMethod = "addAccountFallback")
    public AccountDetails addAccountToCustomer(int customerId, AccountRequest accountRequest) {
        return withAuth(restClient.post()
            .uri(accountServiceUrl + "/customers/{id}/accounts", customerId)
            .body(accountRequest))
            .retrieve()
            .body(AccountDetails.class);
    }

    @SuppressWarnings("unused")
    AccountDetails addAccountFallback(int customerId, AccountRequest accountRequest, Throwable t) {
        throw new DownstreamUnavailableException("account-service unavailable", t);
    }

    @CircuitBreaker(name = "userService", fallbackMethod = "addCustomerFallback")
    @SuppressWarnings("unused")
    AccountDetails addAccountFallback(int customerId, AccountRequest accountRequest, Throwable t) {
        throw new DownstreamUnavailableException("account-service unavailable", t);
    }

    @CircuitBreaker(name = "userService", fallbackMethod = "addCustomerFallback")
    public CustomerDetails addCustomerToBank(CustomerRequest customerRequest) {
        return withAuth(restClient.post()
            .uri(userServiceUrl + "/customers")
            .body(customerRequest))
        return withAuth(restClient.post()
            .uri(userServiceUrl + "/customers")
            .body(customerRequest))
            .retrieve()
            .body(CustomerDetails.class);
    }

    @SuppressWarnings("unused")
    CustomerDetails addCustomerFallback(CustomerRequest customerRequest, Throwable t) {
        throw new DownstreamUnavailableException("user-service unavailable", t);
    }

    public static class DownstreamUnavailableException extends RuntimeException {
        public DownstreamUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    @SuppressWarnings("unused")
    CustomerDetails addCustomerFallback(CustomerRequest customerRequest, Throwable t) {
        throw new DownstreamUnavailableException("user-service unavailable", t);
    }

    public static class DownstreamUnavailableException extends RuntimeException {
        public DownstreamUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
