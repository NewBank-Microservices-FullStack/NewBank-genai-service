package com.newbank.microservices.genai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * #3: Maker-Checker confirmation gating. The model may PROPOSE a write, binding
 * the pending confirmation to the scoped conversation key, action type, exact
 * payload digest, and a short expiration TTL. The write executes only after the
 * user explicitly confirms ({@code confirmWrites=true}) with matching action and payload.
 */
@Service
public class ToolConfirmationService {

    public static final String ACTION_CREATE_CUSTOMER = "CREATE_CUSTOMER";
    public static final String ACTION_CREATE_ACCOUNT = "CREATE_ACCOUNT";
    private static final int MAX_PENDING_ENTRIES = 10_000;

    public record PendingWrite(
        String token,
        String conversationId,
        String actionType,
        String payloadDigest,
        String summary,
        Instant expiresAt
    ) {
        public PendingWrite(String token, String conversationId, String summary) {
            this(token, conversationId, "GENERIC", "", summary, Instant.now().plus(Duration.ofMinutes(5)));
        }

        public boolean isExpired() {
            return expiresAt != null && Instant.now().isAfter(expiresAt);
        }
    }

    private final ConcurrentHashMap<String, PendingWrite> pending = new ConcurrentHashMap<>();
    private final Duration ttl;

    public ToolConfirmationService() {
        this(Duration.ofMinutes(5));
    }

    @Autowired
    public ToolConfirmationService(
            @Value("${newbank.genai.confirmation-ttl-seconds:300}") long ttlSeconds) {
        this(Duration.ofSeconds(Math.max(30, ttlSeconds)));
    }

    ToolConfirmationService(Duration ttl) {
        this.ttl = ttl;
    }

    public PendingWrite propose(String conversationId, String summary) {
        return propose(conversationId, "GENERIC", "", summary);
    }

    public PendingWrite propose(String conversationId, String actionType, String payloadDigest, String summary) {
        evictExpiredIfFull();
        PendingWrite pw = new PendingWrite(
            UUID.randomUUID().toString(),
            conversationId,
            actionType,
            payloadDigest == null ? "" : payloadDigest,
            summary,
            Instant.now().plus(ttl));
        pending.put(conversationId, pw);
        return pw;
    }

    public boolean confirm(String conversationId) {
        PendingWrite removed = pending.remove(conversationId);
        return removed != null && !removed.isExpired();
    }

    public boolean hasPending(String conversationId) {
        PendingWrite pw = pending.get(conversationId);
        if (pw == null) {
            return false;
        }
        if (pw.isExpired()) {
            pending.remove(conversationId, pw);
            return false;
        }
        return true;
    }

    /** Atomically validates action type, payload digest, and TTL, then consumes the pending confirmation. */
    public boolean verifyAndConsume(String conversationId, String actionType, String payloadDigest) {
        PendingWrite pw = pending.get(conversationId);
        if (pw == null) {
            return false;
        }
        if (pw.isExpired()) {
            pending.remove(conversationId, pw);
            return false;
        }
        if (!pw.actionType().equals(actionType)) {
            return false;
        }
        String expected = pw.payloadDigest();
        if (!expected.isEmpty() && !expected.equals(payloadDigest)) {
            return false;
        }
        return pending.remove(conversationId, pw);
    }

    public Optional<PendingWrite> peek(String conversationId) {
        PendingWrite pw = pending.get(conversationId);
        if (pw == null) {
            return Optional.empty();
        }
        if (pw.isExpired()) {
            pending.remove(conversationId, pw);
            return Optional.empty();
        }
        return Optional.of(pw);
    }

    public void cancel(String conversationId) {
        if (conversationId != null) {
            pending.remove(conversationId);
        }
    }

    public static String digest(String canonicalPayload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest((canonicalPayload == null ? "" : canonicalPayload).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private void evictExpiredIfFull() {
        if (pending.size() >= MAX_PENDING_ENTRIES) {
            pending.entrySet().removeIf(e -> e.getValue().isExpired());
            if (pending.size() >= MAX_PENDING_ENTRIES) {
                String victim = pending.keySet().stream().findFirst().orElse(null);
                if (victim != null) {
                    pending.remove(victim);
                }
            }
        }
    }
}
