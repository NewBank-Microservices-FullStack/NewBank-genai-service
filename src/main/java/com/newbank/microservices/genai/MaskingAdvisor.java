package com.newbank.microservices.genai;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.core.Ordered;

/**
 * #15: replaces {@code SimpleLoggerAdvisor} (which logs full customer data)
 * with a metadata-only advisor that logs safe telemetry and redacts accidental
 * sensitive data (PAN/SSN/secrets) from model responses.
 */
public class MaskingAdvisor implements BaseAdvisor {

    private static final Logger LOG = LoggerFactory.getLogger(MaskingAdvisor.class);

    @Override
    public String getName() {
        return "MaskingAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 100;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        if (LOG.isInfoEnabled() && request != null && request.prompt() != null) {
            int msgCount = request.prompt().getInstructions() == null
                ? 0
                : request.prompt().getInstructions().size();
            LOG.info("llm.request messages={} correlationId={}",
                msgCount, CorrelationIdFilter.currentCorrelationId());
        }
        return request;
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        if (response == null || response.chatResponse() == null) {
            return response;
        }
        ChatResponse chatResponse = response.chatResponse();
        if (LOG.isInfoEnabled() && chatResponse.getMetadata() != null) {
            var meta = chatResponse.getMetadata();
            var usage = meta.getUsage();
            LOG.info("llm.response model={} totalTokens={} hasToolCalls={} correlationId={}",
                meta.getModel(),
                usage == null ? 0 : usage.getTotalTokens(),
                chatResponse.hasToolCalls(),
                CorrelationIdFilter.currentCorrelationId());
        }

        List<Generation> generations = chatResponse.getResults();
        if (generations == null || generations.isEmpty()) {
            return response;
        }
        boolean modified = false;
        List<Generation> sanitized = new ArrayList<>(generations.size());
        for (Generation gen : generations) {
            AssistantMessage msg = gen.getOutput();
            String raw = msg == null ? null : msg.getText();
            String masked = PiiMasker.maskSensitive(raw);
            if (raw != null && !raw.equals(masked)) {
                modified = true;
                AssistantMessage safeMsg = AssistantMessage.builder()
                    .content(masked)
                    .properties(msg.getMetadata())
                    .toolCalls(msg.getToolCalls())
                    .media(msg.getMedia())
                    .build();
                sanitized.add(new Generation(safeMsg, gen.getMetadata()));
            }
            else {
                sanitized.add(gen);
            }
        }
        if (!modified) {
            return response;
        }
        ChatResponse safeResponse = new ChatResponse(sanitized, chatResponse.getMetadata());
        return response.mutate().chatResponse(safeResponse).build();
    }
}
