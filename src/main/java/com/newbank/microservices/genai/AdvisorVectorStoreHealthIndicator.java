package com.newbank.microservices.genai;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Exposes advisor RAG vector-store readiness and document count via {@code /actuator/health}.
 * Keeps status UP (with {@code degraded=true} when unpopulated) so startup never blocks.
 */
@Component("advisorVectorStore")
public class AdvisorVectorStoreHealthIndicator implements HealthIndicator {

    private final VectorStoreController vectorStoreController;

    public AdvisorVectorStoreHealthIndicator(VectorStoreController vectorStoreController) {
        this.vectorStoreController = vectorStoreController;
    }

    @Override
    public Health health() {
        Health.Builder builder = Health.up()
            .withDetail("status", vectorStoreController.getLastStatus())
            .withDetail("documentCount", vectorStoreController.getLastDocumentCount())
            .withDetail("degraded", !"READY".equals(vectorStoreController.getLastStatus()));
        if (vectorStoreController.getLastRefreshAt() != null) {
            builder.withDetail("lastRefreshAt", vectorStoreController.getLastRefreshAt().toString());
        }
        if (vectorStoreController.getLastError() != null) {
            builder.withDetail("lastError", vectorStoreController.getLastError());
        }
        return builder.build();
    }
}
