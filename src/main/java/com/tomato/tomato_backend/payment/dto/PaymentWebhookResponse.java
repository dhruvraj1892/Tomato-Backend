package com.tomato.tomato_backend.payment.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.UUID;

public record PaymentWebhookResponse(
        boolean received,
        String status,
        @JsonProperty("event_id") String eventId,
        @JsonProperty("order_id") UUID orderId
) {}
