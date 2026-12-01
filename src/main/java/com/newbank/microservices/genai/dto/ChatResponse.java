package com.newbank.microservices.genai.dto;

import java.time.Instant;

/**
 * #11: structured response with the resolved conversation id, model name,
 * latency, and any pending Maker-Checker write confirmation awaiting user approval.
 */
public record ChatResponse(
        String reply,
        String conversationId,
        String model,
        long latencyMs,
        PendingAction pendingConfirmation) {

    public record PendingAction(String token, String actionType, String summary, Instant expiresAt) {
    }

    public ChatResponse(String reply, String conversationId, String model, long latencyMs) {
        this(reply, conversationId, model, latencyMs, null);
    }
}
