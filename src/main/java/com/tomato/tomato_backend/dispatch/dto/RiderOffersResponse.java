package com.tomato.tomato_backend.dispatch.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.UUID;

public record RiderOffersResponse(List<Offer> offers) {
    public record Offer(
            @JsonProperty("offer_id") UUID offerId,
            @JsonProperty("order_id") UUID orderId
    ) {}
}
