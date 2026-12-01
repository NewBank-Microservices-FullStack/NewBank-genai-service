package com.newbank.microservices.genai;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

/**
 * #14: metrics for model latency, estimated token usage, estimated USD cost,
 * guardrail blocks, rate limits, and tool-call success/failure.
 */
@Component
public class ModelMetrics {

    private final MeterRegistry registry;
    private final Timer latency;
    private final Counter toolSuccess;
    private final Counter toolFailure;
    private final Counter tokens;
    private final Counter guardrailBlocked;
    private final Counter rateLimited;
    private final Counter estimatedCostMillicents;

    public ModelMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.latency = Timer.builder("genai.model.latency").description("Chat model latency").register(registry);
        this.toolSuccess = Counter.builder("genai.tool.calls").tag("outcome", "success").register(registry);
        this.toolFailure = Counter.builder("genai.tool.calls").tag("outcome", "failure").register(registry);
        this.tokens = Counter.builder("genai.tokens").description("Estimated tokens").register(registry);
        this.guardrailBlocked = Counter.builder("genai.guardrails.blocked").description("Blocked prompts").register(registry);
        this.rateLimited = Counter.builder("genai.ratelimit.rejected").description("Rate limited requests").register(registry);
        this.estimatedCostMillicents = Counter.builder("genai.cost.millicents")
            .description("Estimated model cost in thousandths of a cent (USD)")
            .register(registry);
    }

    public Timer.Sample start() {
        return Timer.start(registry);
    }

    public void stopLatency(Timer.Sample sample) {
        sample.stop(latency);
    }

    public void toolOk() {
        toolSuccess.increment();
    }

    public void toolOk(String toolName) {
        toolSuccess.increment();
        Counter.builder("genai.tool.calls.by_name")
            .tag("tool", toolName)
            .tag("outcome", "success")
            .register(registry)
            .increment();
    }

    public void toolFail() {
        toolFailure.increment();
    }

    public void toolFail(String toolName) {
        toolFailure.increment();
        Counter.builder("genai.tool.calls.by_name")
            .tag("tool", toolName)
            .tag("outcome", "failure")
            .register(registry)
            .increment();
    }

    public void addTokens(long n) {
        if (n > 0) {
            tokens.increment(n);
        }
    }

    public void addEstimatedCostUsd(double usd) {
        if (usd > 0) {
            estimatedCostMillicents.increment(usd * 100_000.0);
        }
    }

    public void guardrailBlocked() {
        guardrailBlocked.increment();
    }

    public void rateLimited() {
        rateLimited.increment();
    }
}
