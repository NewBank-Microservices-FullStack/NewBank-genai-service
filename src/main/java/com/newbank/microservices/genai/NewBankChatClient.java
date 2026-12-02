package com.newbank.microservices.genai;

import static org.springframework.ai.chat.memory.ChatMemory.CONVERSATION_ID;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.micrometer.core.instrument.Timer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import com.newbank.microservices.genai.dto.ChatRequest;
import com.newbank.microservices.genai.dto.ChatResponse;

/**
 * #1: every call requires a JWT (see {@link SecurityConfig}). #2: chat memory and
 * Maker-Checker confirmations are keyed by a user-scoped key derived from JWT subject +
 * conversation/session id to prevent cross-tenant IDOR. #11: JSON DTO in/out plus
 * SSE streaming, Bean Validation, Idempotency-Key support, and RFC 7807 errors.
 */
@RestController
@RequestMapping("/")
@SecurityRequirement(name = "bearer-jwt")
@SecurityRequirement(name = "bearer-jwt")
public class NewBankChatClient {

    private static final Logger LOG = LoggerFactory.getLogger(NewBankChatClient.class);

    private final ChatClient chatClient;
    private final Guardrails guardrails;
    private final ModelMetrics metrics;
    private final RateLimiterRegistry limiterRegistry;
    private final ConcurrentHashMap<String, RateLimiter> perUserLimiters;
    private final ToolConfirmationService confirmations;
    private final IdempotencyService idempotencyService;
    private final AuditService auditService;
    private final String defaultModelName;

    public NewBankChatClient(ChatClient.Builder builder, ChatMemory chatMemory, BankTools bankTools,
            Guardrails guardrails, ModelMetrics metrics,
            RateLimiterRegistry limiterRegistry,
            ConcurrentHashMap<String, RateLimiter> perUserLimiters,
            ToolConfirmationService confirmations,
            IdempotencyService idempotencyService,
            AuditService auditService,
            @Value("${spring.ai.openai.chat.options.model:gpt-4o-mini}") String defaultModelName) {
        this.guardrails = guardrails;
        this.metrics = metrics;
        this.limiterRegistry = limiterRegistry;
        this.perUserLimiters = perUserLimiters;
        this.confirmations = confirmations;
        this.idempotencyService = idempotencyService;
        this.auditService = auditService;
        this.defaultModelName = defaultModelName;
        this.chatClient = builder
            .defaultSystem(Guardrails.SYSTEM_PROMPT)
            .defaultSystem(Guardrails.SYSTEM_PROMPT)
            .defaultAdvisors(
                MessageChatMemoryAdvisor.builder(chatMemory)
                    .order(10)
                    .build(),
                // #15: metadata-only & PII-masking advisor; SimpleLoggerAdvisor is gone.
                new MaskingAdvisor())
            .defaultTools(bankTools)
            .build();
    }

    /** #2: resolve the client-facing conversation id — explicit id wins, never a shared default. */
    static String conversationId(ChatRequest req, String userId) {
        if (req.conversationId() != null && !req.conversationId().isBlank()) {
            return req.conversationId();
        }
        if (req.sessionId() != null && !req.sessionId().isBlank()) {
            return "sess-" + req.sessionId();
        }
        if (userId != null) {
            return "user-" + userId;
        }
        return "anon-" + UUID.randomUUID();
    }

    /** Binds memory and confirmation state to the authenticated user to prevent IDOR. */
    static String scopedConversationKey(String userId, String convId) {
        String owner = (userId == null || userId.isBlank()) ? "anonymous" : userId;
        return owner + "::" + convId;
    }

    static String currentUserId() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? null : String.valueOf(auth.getName());
    }

    private void checkRateLimit(String userId) {
        RateLimiter limiter = perUserLimiters.computeIfAbsent(
            userId == null ? "anonymous" : userId,
            k -> limiterRegistry.rateLimiter("chatPerUser-" + k));
        if (!limiter.acquirePermission()) {
            metrics.rateLimited();
            auditService.record("RATE_LIMITED", userId, "-", "Chat", "-", "REJECTED",
                "Per-user rate limit exceeded");
            throw new RateLimitedException("Too many requests. Try again later.");
        }
    }

    @PostMapping("/chatclient")
    @Operation(summary = "Chat with the NewBank assistant")
    public ChatResponse exchange(
            @Valid @RequestBody ChatRequest request,
            @Parameter(description = "Optional idempotency key for safe retries")
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        String userId = currentUserId();
        Optional<ChatResponse> cached = idempotencyService.getIfPresent(userId, idempotencyKey);
        if (cached.isPresent()) {
            LOG.info("idempotent replay userId={} correlationId={}",
                userId, CorrelationIdFilter.currentCorrelationId());
            return cached.get();
        }

        String convId = conversationId(request, userId);
        String scopedKey = scopedConversationKey(userId, convId);
        try {
            guardrails.moderate(request.message());
        }
        catch (Guardrails.GuardrailException ex) {
            auditService.record("GUARDRAIL_BLOCKED", userId, scopedKey, "Chat", convId, "BLOCKED", ex.getMessage());
            throw ex;
        }

        checkRateLimit(userId);
        String capped = guardrails.enforceLength(request.message());
        long promptTokensEst = capped == null ? 0 : Math.max(1, capped.length() / 4);
        guardrails.checkAndReserveBudget(userId, promptTokensEst);

        long start = System.currentTimeMillis();
        Timer.Sample sample = metrics.start();
        try {
            var aiResponse = this.chatClient.prompt()
                .user(capped)
                .advisors(a -> a.param(CONVERSATION_ID, scopedKey))
                .toolContext(Map.of(
                    "conversationId", scopedKey,
                    "userId", userId == null ? "anonymous" : userId,
                    "confirmed", request.isConfirmWrites()))
                .call()
                .chatResponse();

            String reply = aiResponse != null && aiResponse.getResult() != null
                && aiResponse.getResult().getOutput() != null
                ? aiResponse.getResult().getOutput().getText()
                : "";
            String resolvedModel = (aiResponse != null && aiResponse.getMetadata() != null
                && aiResponse.getMetadata().getModel() != null
                && !aiResponse.getMetadata().getModel().isBlank())
                ? aiResponse.getMetadata().getModel()
                : defaultModelName;

            long completionTokensEst = reply == null ? 0 : reply.length() / 4;
            long totalTokens = promptTokensEst + completionTokensEst;
            if (aiResponse != null && aiResponse.getMetadata() != null
                    && aiResponse.getMetadata().getUsage() != null
                    && aiResponse.getMetadata().getUsage().getTotalTokens() != null
                    && aiResponse.getMetadata().getUsage().getTotalTokens() > 0) {
                totalTokens = aiResponse.getMetadata().getUsage().getTotalTokens();
            }
            metrics.addTokens(totalTokens);
            guardrails.recordActualTokens(userId, Math.max(0, totalTokens - promptTokensEst));
            metrics.addEstimatedCostUsd(guardrails.estimateCostUsd(
                capped == null ? 0 : capped.length(),
                reply == null ? 0 : reply.length()));

            ChatResponse.PendingAction pendingAction = confirmations.peek(scopedKey)
                .map(pw -> new ChatResponse.PendingAction(
                    pw.token(), pw.actionType(), pw.summary(), pw.expiresAt()))
                .orElse(null);

            ChatResponse response = new ChatResponse(
                reply, convId, resolvedModel, System.currentTimeMillis() - start, pendingAction);
            idempotencyService.store(userId, idempotencyKey, response);
            auditService.record("CHAT_QUERY", userId, scopedKey, "Chat", convId, "SUCCESS",
                "confirmWrites=" + request.isConfirmWrites() + " tokens=" + totalTokens);
            return response;
        }
        finally {
            metrics.stopLatency(sample);
        }
    }

    @PostMapping(value = "/chatclient/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Streaming chat (SSE)")
    public Flux<String> stream(@Valid @RequestBody ChatRequest request) {
        String userId = currentUserId();
        String convId = conversationId(request, userId);
        String scopedKey = scopedConversationKey(userId, convId);
        try {
            guardrails.moderate(request.message());
        }
        catch (Guardrails.GuardrailException ex) {
            auditService.record("GUARDRAIL_BLOCKED", userId, scopedKey, "ChatStream", convId, "BLOCKED", ex.getMessage());
            throw ex;
        }

        checkRateLimit(userId);
        String capped = guardrails.enforceLength(request.message());
        long promptTokensEst = capped == null ? 0 : Math.max(1, capped.length() / 4);
        guardrails.checkAndReserveBudget(userId, promptTokensEst);

        LOG.info("stream chat conversation={} correlationId={}",
            convId, CorrelationIdFilter.currentCorrelationId());
        Timer.Sample sample = metrics.start();
        AtomicLong completionChars = new AtomicLong(0);

        return this.chatClient.prompt()
            .user(capped)
            .advisors(a -> a.param(CONVERSATION_ID, scopedKey))
            .toolContext(Map.of(
                "conversationId", scopedKey,
                "userId", userId == null ? "anonymous" : userId,
                "confirmed", request.isConfirmWrites()))
            .stream()
            .content()
            .doOnNext(chunk -> {
                if (chunk != null) {
                    completionChars.addAndGet(chunk.length());
                }
            })
            .doOnComplete(() -> {
                long completionTokens = completionChars.get() / 4;
                metrics.addTokens(promptTokensEst + completionTokens);
                guardrails.recordActualTokens(userId, completionTokens);
                metrics.addEstimatedCostUsd(guardrails.estimateCostUsd(
                    capped == null ? 0 : capped.length(),
                    (int) Math.min(Integer.MAX_VALUE, completionChars.get())));
                auditService.record("CHAT_STREAM", userId, scopedKey, "ChatStream", convId, "SUCCESS",
                    "confirmWrites=" + request.isConfirmWrites());
            })
            .doOnError(err -> auditService.record("CHAT_STREAM", userId, scopedKey,
                "ChatStream", convId, "FAILURE", err.getMessage()))
            .doFinally(sig -> metrics.stopLatency(sample));
    }

    public static class RateLimitedException extends RuntimeException {
        public RateLimitedException(String message) {
            super(message);
        }
    }
}
