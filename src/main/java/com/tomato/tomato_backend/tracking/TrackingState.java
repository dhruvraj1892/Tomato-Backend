package com.tomato.tomato_backend.tracking;

import com.tomato.tomato_backend.order.entity.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/** Internal, per-order state retained only while one or more SSE clients are connected. */
record TrackingState(
        UUID orderId,
        OrderStatus status,
        UUID riderId,
        double restaurantLat,
        double restaurantLng,
        double deliveryLat,
        double deliveryLng,
        RiderLocation riderLocation,
        Integer etaSeconds,
        Instant timestamp
) {
    TrackingState withLocation(RiderLocation location, Integer newEtaSeconds, Instant eventTimestamp) {
        return new TrackingState(
                orderId, status, riderId, restaurantLat, restaurantLng, deliveryLat, deliveryLng,
                location, newEtaSeconds, eventTimestamp);
    }
}
