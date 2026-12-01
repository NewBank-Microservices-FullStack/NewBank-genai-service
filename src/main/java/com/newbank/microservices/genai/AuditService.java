package com.newbank.microservices.genai;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Structured banking compliance audit trail. Emits PII-redacted records to a
 * dedicated {@code AUDIT} logger and retains a bounded recent window for admin review.
 */
@Service
public class AuditService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("com.newbank.microservices.genai.AUDIT");
    private static final int MAX_RETAINED_EVENTS = 500;

    public record AuditEvent(
        String eventId,
        Instant timestamp,
        String correlationId,
        String userId,
        String action,
        String resourceType,
        String resourceId,
        String outcome,
        String details
    ) {
    }

    private final ConcurrentLinkedDeque<AuditEvent> recentEvents = new ConcurrentLinkedDeque<>();

    public AuditEvent record(String action, String userId, String conversationId,
            String resourceType, String resourceId, String outcome, String details) {
        String safeUser = (userId == null || userId.isBlank()) ? "anonymous" : PiiMasker.maskSensitive(userId);
        String safeConv = conversationId == null ? "-" : conversationId;
        String safeDetails = details == null ? "" : PiiMasker.maskSensitive(details);
        AuditEvent event = new AuditEvent(
            UUID.randomUUID().toString(),
            Instant.now(),
            CorrelationIdFilter.currentCorrelationId(),
            safeUser,
            action,
            resourceType,
            resourceId,
            outcome,
            safeDetails
        );
        recentEvents.addFirst(event);
        while (recentEvents.size() > MAX_RETAINED_EVENTS) {
            recentEvents.pollLast();
        }
        AUDIT_LOG.info(
            "eventId={} correlationId={} userId={} conv={} action={} resourceType={} resourceId={} outcome={} details={}",
            event.eventId(), event.correlationId(), event.userId(), safeConv,
            event.action(), event.resourceType(), event.resourceId(), event.outcome(), event.details());
        return event;
    }

    public List<AuditEvent> recent(int limit) {
        int capped = Math.max(1, Math.min(limit, MAX_RETAINED_EVENTS));
        List<AuditEvent> result = new ArrayList<>(capped);
        for (AuditEvent event : recentEvents) {
            result.add(event);
            if (result.size() >= capped) {
                break;
            }
        }
        return result;
    }
}
