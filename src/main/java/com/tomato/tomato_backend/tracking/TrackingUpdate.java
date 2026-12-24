package com.tomato.tomato_backend.tracking;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/** JSON payload sent by every order-tracking SSE event. */
public record TrackingUpdate(
        @JsonProperty("order_id") UUID orderId,
        OrderStatus status,
        @JsonProperty("rider_id") UUID riderId,
        @JsonProperty("rider_location") RiderLocation riderLocation,
        @JsonProperty("eta_seconds") Integer etaSeconds,
        @JsonProperty("timestamp") Instant timestamp
) {
    static TrackingUpdate from(TrackingState state) {
        return new TrackingUpdate(
                state.orderId(), state.status(), state.riderId(), state.riderLocation(),
                state.etaSeconds(), state.timestamp());
    }
}
