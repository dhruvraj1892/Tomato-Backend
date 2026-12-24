package com.tomato.tomato_backend.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import com.tomato.tomato_backend.rider.entity.RiderStatus;
import com.tomato.tomato_backend.tracking.RiderLocation;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Immutable output of the only order-data tool available to customer support. */
public record OrderSupportContext(
        @JsonProperty("order_id") UUID orderId,
        OrderStatus status,
        @JsonProperty("payment_status") PaymentStatus paymentStatus,
        RestaurantInfo restaurant,
        RiderInfo rider,
        @JsonProperty("rider_location") RiderLocation riderLocation,
        @JsonProperty("eta_seconds") Integer etaSeconds,
        OrderTimestamps timestamps,
        @JsonProperty("status_history") List<StatusHistoryEntry> statusHistory,
        @JsonProperty("observed_at") Instant observedAt
) {
    public record RestaurantInfo(
            String name,
            @JsonProperty("avg_prep_minutes") int averagePrepMinutes,
            @JsonProperty("preparation_progress") String preparationProgress
    ) {}

    public record RiderInfo(
            @JsonProperty("rider_id") UUID riderId,
            RiderStatus status
    ) {}

    public record OrderTimestamps(
            @JsonProperty("placed_at") Instant placedAt,
            @JsonProperty("accepted_at") Instant acceptedAt,
            @JsonProperty("ready_at") Instant readyAt,
            @JsonProperty("picked_up_at") Instant pickedUpAt,
            @JsonProperty("delivered_at") Instant deliveredAt,
            @JsonProperty("cancelled_at") Instant cancelledAt
    ) {}

    public record StatusHistoryEntry(
            OrderStatus from,
            OrderStatus to,
            @JsonProperty("occurred_at") Instant occurredAt,
            String reason
    ) {}
}
