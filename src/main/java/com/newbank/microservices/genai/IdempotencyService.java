package com.newbank.microservices.genai;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.newbank.microservices.genai.dto.ChatResponse;

/**
 * Banking-grade idempotency cache keyed by {@code (userId, Idempotency-Key)} so
 * network retries on {@code POST /chatclient} do not duplicate LLM calls or writes.
 */
@Service
public class IdempotencyService {

    private static final int MAX_ENTRIES = 5_000;

    private record Entry(ChatResponse response, Instant expiresAt) {
        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    private final ConcurrentHashMap<String, Entry> cache = new ConcurrentHashMap<>();
    private final Duration ttl;

    public IdempotencyService(
            @Value("${newbank.genai.idempotency-ttl-seconds:300}") long ttlSeconds) {
        this.ttl = Duration.ofSeconds(Math.max(30, ttlSeconds));
    }

    public Optional<ChatResponse> getIfPresent(String userId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        String composite = compositeKey(userId, idempotencyKey);
        Entry entry = cache.get(composite);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.isExpired()) {
            cache.remove(composite, entry);
            return Optional.empty();
        }
        return Optional.of(entry.response());
    }

    public void store(String userId, String idempotencyKey, ChatResponse response) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || response == null) {
            return;
        }
        if (cache.size() >= MAX_ENTRIES) {
            cache.entrySet().removeIf(e -> e.getValue().isExpired());
            if (cache.size() >= MAX_ENTRIES) {
                String victim = cache.keySet().stream().findFirst().orElse(null);
                if (victim != null) {
                    cache.remove(victim);
                }
            }
        }
        cache.put(compositeKey(userId, idempotencyKey), new Entry(response, Instant.now().plus(ttl)));
    }

    private static String compositeKey(String userId, String idempotencyKey) {
        return (userId == null ? "anonymous" : userId) + "::" + idempotencyKey.trim();
    }
}
