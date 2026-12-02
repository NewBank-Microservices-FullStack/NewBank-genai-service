package com.newbank.microservices.genai;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import com.newbank.microservices.genai.dto.Advisor;

/**
 * #17 + #4: the advisor index is built at RUNTIME from advisors-service (#7:
 * URL configurable + load-balanced), validated before swap, and indexed with
 * deterministic document IDs to prevent duplicate entries across refreshes.
 * Startup refresh is async on a bounded executor so startup never blocks.
 */
@Configuration
@EnableAsync
public class VectorStoreController {

    private final Logger logger = LoggerFactory.getLogger(VectorStoreController.class);
    private final Logger logger = LoggerFactory.getLogger(VectorStoreController.class);
    private final VectorStore vectorStore;
    private final EmbeddingModel embeddingModel;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String advisorsUrl;
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    private volatile Instant lastRefreshAt;
    private volatile int lastDocumentCount;
    private volatile String lastStatus = "INITIALIZING";
    private volatile String lastError;

    public VectorStoreController(VectorStore vectorStore,
            EmbeddingModel embeddingModel,
            RestClient.Builder loadBalancedRestClientBuilder,
            @Value("${newbank.genai.advisors-url:http://advisors-service}") String advisorsUrl) {
        this(vectorStore, embeddingModel, loadBalancedRestClientBuilder, new ObjectMapper(), advisorsUrl);
    }

    @Autowired
    public VectorStoreController(VectorStore vectorStore,
            EmbeddingModel embeddingModel,
            RestClient.Builder loadBalancedRestClientBuilder,
            ObjectMapper objectMapper,
            @Value("${newbank.genai.advisors-url:http://advisors-service}") String advisorsUrl) {
        this.vectorStore = vectorStore;
        this.embeddingModel = embeddingModel;
        this.restClient = loadBalancedRestClientBuilder.build();
        this.objectMapper = objectMapper;
        this.advisorsUrl = advisorsUrl;
    }

    /** Fire-and-forget refresh; startup never blocks on embedding (#17). */
    @Async("advisorRefreshExecutor")
    @EventListener
    public void loadAdvisorDataToVectorStoreOnStartup(ApplicationStartedEvent event) {
        try {
            refresh();
        }
        catch (Exception e) {
            lastStatus = "DEGRADED";
            lastError = e.getMessage();
            logger.error("advisor index refresh failed; chat continues without fresh advisors", e);
        }
    }

    /** Re-fetch advisors, re-embed, validate, then upsert with deterministic IDs. */
    public synchronized int refresh() {
        if (!refreshing.compareAndSet(false, true)) {
            logger.info("advisor refresh already in progress; skipping concurrent trigger");
            return lastDocumentCount;
        }
        try {
            List<Advisor> advisors = restClient.get()
                .uri(advisorsUrl + "/advisors")
                .retrieve()
                .body(new ParameterizedTypeReference<List<Advisor>>() {});
            if (advisors == null || advisors.isEmpty()) {
                lastStatus = "EMPTY";
                lastError = "advisors-service returned no advisors";
                logger.warn("advisor refresh returned no advisors; keeping existing index");
                return 0;
            }

            List<Document> documents = advisors.stream()
                .map(this::toDocument)
                .toList();

            // Validate a sample embedding before updating the vector store (#4).
            float[] probe = embeddingModel.embed(documents.get(0).getText());
            if (probe == null || probe.length == 0) {
                lastStatus = "DEGRADED";
                lastError = "empty probe embedding";
                logger.error("advisor refresh validation failed (empty embedding); keeping existing index");
                return 0;
            }

            List<String> ids = documents.stream().map(Document::getId).toList();
            vectorStore.delete(ids);
            vectorStore.add(documents);

            lastRefreshAt = Instant.now();
            lastDocumentCount = documents.size();
            lastStatus = "READY";
            lastError = null;
            logger.info("advisor index refreshed with {} documents", documents.size());
            return documents.size();
        }
        catch (RuntimeException e) {
            lastStatus = "DEGRADED";
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            throw e;
        }
        finally {
            refreshing.set(false);
        }
    }

    private Document toDocument(Advisor advisor) {
        String id = advisor.id() != null
            ? "advisor-" + advisor.id()
            : "advisor-" + ToolConfirmationService.digest(
                String.valueOf(advisor.firstName()) + "|" + String.valueOf(advisor.lastName()));
        String json;
        try {
            json = objectMapper.writeValueAsString(advisor);
        }
        catch (JacksonException e) {
            json = advisor.toString();
        }
        return Document.builder()
            .id(id)
            .text(json)
            .metadata(Map.of("source", "advisors-service", "advisorId", String.valueOf(advisor.id())))
            .build();
    }

    public Resource convertListToJsonResource(List<Advisor> advisors) {
        try {
            String json = objectMapper.writeValueAsString(advisors);
            return new ByteArrayResource(json.getBytes());
            return new ByteArrayResource(json.getBytes());
        }
        catch (Exception e) {
        catch (Exception e) {
            logger.error("Error processing JSON in the convertListToJsonResource function", e);
            return null;
        }
    }

    public Instant getLastRefreshAt() {
        return lastRefreshAt;
    }

    public int getLastDocumentCount() {
        return lastDocumentCount;
    }

    public String getLastStatus() {
        return lastStatus;
    }

    public String getLastError() {
        return lastError;
    }
}
