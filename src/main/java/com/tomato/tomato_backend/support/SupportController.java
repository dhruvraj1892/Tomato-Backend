package com.tomato.tomato_backend.support;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.support.dto.SupportChatRequest;
import com.tomato.tomato_backend.support.dto.SupportChatResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
@Tag(name = "Customer support", description = "Grounded order support and operational delay assessment")
public class SupportController {

    private final SupportChatService supportChatService;

    public SupportController(SupportChatService supportChatService) {
        this.supportChatService = supportChatService;
    }

    @PostMapping({"/chat", "/ask"})
    @Operation(summary = "Ask a grounded question about an order",
            description = "Available at both /api/support/chat and /api/support/ask for spec compatibility.")
    public ResponseEntity<SupportChatResponse> chat(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody SupportChatRequest request
    ) {
        return ResponseEntity.ok(supportChatService.chat(principal, request));
    }

    @GetMapping("/orders/{id}/delay-classification")
    @Operation(summary = "Get the evidence-based, non-certain delay classification for an order")
    public ResponseEntity<DelayClassificationResult> delayClassification(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") UUID orderId
    ) {
        return ResponseEntity.ok(supportChatService.classifyDelay(principal, orderId));
    }
}
