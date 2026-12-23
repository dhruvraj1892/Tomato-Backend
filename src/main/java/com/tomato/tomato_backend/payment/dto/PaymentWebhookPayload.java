package com.tomato.tomato_backend.payment.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.UUID;

public record PaymentWebhookPayload(
        String id,
        String type,
        PaymentData data
) {
    public record PaymentData(
            @JsonProperty("order_id") UUID orderId,
            BigDecimal amount
    ) {}
}
