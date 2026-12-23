package com.tomato.tomato_backend.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderResponse(
        UUID id,
        @JsonProperty("customer_id") UUID customerId,
        @JsonProperty("restaurant_id") UUID restaurantId,
        @JsonProperty("rider_id") UUID riderId,
        OrderStatus status,
        @JsonProperty("payment_status") PaymentStatus paymentStatus,
        BigDecimal total,
        @JsonProperty("delivery_lat") double deliveryLat,
        @JsonProperty("delivery_lng") double deliveryLng,
        @JsonProperty("eta_seconds") Integer etaSeconds,
        @JsonProperty("delay_reason") String delayReason,
        @JsonProperty("placed_at") Instant placedAt,
        @JsonProperty("accepted_at") Instant acceptedAt,
        @JsonProperty("ready_at") Instant readyAt,
        @JsonProperty("picked_up_at") Instant pickedUpAt,
        @JsonProperty("delivered_at") Instant deliveredAt,
        @JsonProperty("cancelled_at") Instant cancelledAt
) {
    public static OrderResponse from(Order order) {
        return new OrderResponse(
                order.getId(),
                order.getCustomer().getId(),
                order.getRestaurant().getId(),
                order.getRider() != null ? order.getRider().getId() : null,
                order.getStatus(),
                order.getPaymentStatus(),
                Order.normalizeMoney(order.getTotal()),
                order.getDeliveryLat(),
                order.getDeliveryLng(),
                order.getEtaSeconds(),
                order.getDelayReason(),
                order.getPlacedAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getPickedUpAt(),
                order.getDeliveredAt(),
                order.getCancelledAt());
    }
}
