package com.newbank.microservices.genai;

import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.newbank.microservices.genai.dto.ChatResponse;

/**
 * Operational and governance endpoints for conversation lifecycle, Maker-Checker
 * confirmation inspection, admin advisor re-indexing, and compliance audit review.
 */
@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearer-jwt")
public class BankingApiController {

    private final ChatMemory chatMemory;
    private final ToolConfirmationService confirmations;
    private final AuditService auditService;
    private final VectorStoreController vectorStoreController;

    public BankingApiController(ChatMemory chatMemory,
            ToolConfirmationService confirmations,
            AuditService auditService,
            VectorStoreController vectorStoreController) {
        this.chatMemory = chatMemory;
        this.confirmations = confirmations;
        this.auditService = auditService;
        this.vectorStoreController = vectorStoreController;
    }

    @GetMapping("/conversations/{conversationId}/pending")
    @Operation(summary = "Inspect any pending Maker-Checker confirmation for the caller's conversation")
    public ResponseEntity<ChatResponse.PendingAction> getPending(@PathVariable String conversationId) {
        String userId = NewBankChatClient.currentUserId();
        String scopedKey = NewBankChatClient.scopedConversationKey(userId, conversationId);
        return confirmations.peek(scopedKey)
            .map(pw -> ResponseEntity.ok(new ChatResponse.PendingAction(
                pw.token(), pw.actionType(), pw.summary(), pw.expiresAt())))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @DeleteMapping("/conversations/{conversationId}")
    @Operation(summary = "Clear conversation memory and cancel any pending confirmation for the caller")
    public ResponseEntity<Map<String, String>> clearConversation(@PathVariable String conversationId) {
        String userId = NewBankChatClient.currentUserId();
        String scopedKey = NewBankChatClient.scopedConversationKey(userId, conversationId);
        chatMemory.clear(scopedKey);
        confirmations.cancel(scopedKey);
        auditService.record("CONVERSATION_CLEARED", userId, scopedKey, "Conversation", conversationId,
            "SUCCESS", "Cleared memory and pending confirmation");
        return ResponseEntity.ok(Map.of("status", "cleared", "conversationId", conversationId));
    }

    @GetMapping("/audit")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "List recent PII-redacted compliance audit events (ADMIN only)")
    public List<AuditService.AuditEvent> recentAuditEvents(
            @RequestParam(defaultValue = "50") int limit) {
        return auditService.recent(limit);
    }

    @PostMapping("/admin/advisors/refresh")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Trigger an on-demand refresh of the advisor vector index (ADMIN only)")
    public Map<String, Object> refreshAdvisors() {
        int indexed = vectorStoreController.refresh();
        auditService.record("ADVISOR_INDEX_REFRESH", NewBankChatClient.currentUserId(), "-",
            "VectorStore", "advisors", "SUCCESS", "indexed=" + indexed);
        return Map.of(
            "status", vectorStoreController.getLastStatus(),
            "documentCount", indexed);
    }
}
