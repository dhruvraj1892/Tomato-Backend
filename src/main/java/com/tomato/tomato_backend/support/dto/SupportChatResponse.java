package com.tomato.tomato_backend.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_backend.support.DelayClassificationResult;
import com.tomato.tomato_backend.support.SupportIntent;
import java.time.Instant;
import java.util.UUID;

public record SupportChatResponse(
        @JsonProperty("order_id") UUID orderId,
        String answer,
        SupportIntent intent,
        @JsonProperty("delay_classification") DelayClassificationResult delayClassification,
        @JsonProperty("answer_source") AnswerSource answerSource,
        @JsonProperty("responded_at") Instant respondedAt
) {
    public enum AnswerSource {
        LLM_INTENT_WITH_GROUNDED_FACTS,
        GROUNDED_FALLBACK
    }
}
