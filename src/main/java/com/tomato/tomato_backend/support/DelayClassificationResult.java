package com.tomato.tomato_backend.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

public record DelayClassificationResult(
        @JsonProperty("order_id") UUID orderId,
        DelayClassification classification,
        DelayConfidence confidence,
        String explanation,
        @JsonProperty("evaluated_at") Instant evaluatedAt
) {}
