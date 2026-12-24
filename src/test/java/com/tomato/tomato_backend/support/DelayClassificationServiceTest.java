package com.tomato.tomato_backend.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import com.tomato.tomato_backend.rider.entity.RiderStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DelayClassificationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private final DelayClassificationService service = new DelayClassificationService(Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void classifiesEveryOperationalDelayCategoryAndNoDelay() {
        assertThat(service.classify(context(OrderStatus.PLACED, PaymentStatus.PENDING, null, null,
                NOW.minusSeconds(301), null, null)).classification()).isEqualTo(DelayClassification.PAYMENT_DELAY);
        assertThat(service.classify(context(OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED, null, null,
                NOW.minusSeconds(1_000), NOW.minusSeconds(1_000), null)).classification())
                .isEqualTo(DelayClassification.RESTAURANT_PREPARATION_DELAY);
        assertThat(service.classify(context(OrderStatus.READY, PaymentStatus.SUCCEEDED, null, null,
                NOW.minusSeconds(1_000), NOW.minusSeconds(900), NOW.minusSeconds(301))).classification())
                .isEqualTo(DelayClassification.RIDER_ASSIGNMENT_DELAY);
        assertThat(service.classify(context(OrderStatus.READY, PaymentStatus.SUCCEEDED, UUID.randomUUID(), null,
                NOW.minusSeconds(1_000), NOW.minusSeconds(900), NOW.minusSeconds(601))).classification())
                .isEqualTo(DelayClassification.RIDER_PICKUP_DELAY);
        assertThat(service.classify(context(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, UUID.randomUUID(), 60,
                NOW.minusSeconds(1_000), NOW.minusSeconds(900), NOW.minusSeconds(200), NOW.minusSeconds(361)))
                .classification()).isEqualTo(DelayClassification.DELIVERY_DELAY);
        assertThat(service.classify(context(OrderStatus.PLACED, PaymentStatus.SUCCEEDED, null, null,
                NOW.minusSeconds(60), null, null)).classification()).isEqualTo(DelayClassification.NO_DELAY);
    }

    @Test
    void returnsUnknownForIncompletePickedUpTrackingData() {
        DelayClassificationResult result = service.classify(context(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED,
                UUID.randomUUID(), null, NOW.minusSeconds(500), NOW.minusSeconds(400), NOW.minusSeconds(200), null));

        assertThat(result.classification()).isEqualTo(DelayClassification.UNKNOWN);
        assertThat(result.confidence()).isEqualTo(DelayConfidence.LOW);
    }

    @Test
    void handlesTerminalPaymentFailureMissingTimestampsAndHistoryFallback() {
        assertThat(service.classify(context(OrderStatus.CANCELLED, PaymentStatus.SUCCEEDED, null, null,
                NOW.minusSeconds(500), null, null)).classification()).isEqualTo(DelayClassification.UNKNOWN);
        assertThat(service.classify(context(OrderStatus.DELIVERED, PaymentStatus.SUCCEEDED, UUID.randomUUID(), 0,
                NOW.minusSeconds(1_000), NOW.minusSeconds(900), NOW.minusSeconds(600), NOW.minusSeconds(300)))
                .classification()).isEqualTo(DelayClassification.NO_DELAY);
        assertThat(service.classify(context(OrderStatus.PLACED, PaymentStatus.FAILED, null, null,
                NOW.minusSeconds(30), null, null)).classification()).isEqualTo(DelayClassification.PAYMENT_DELAY);
        assertThat(service.classify(context(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, UUID.randomUUID(), 600,
                NOW.minusSeconds(1_000), NOW.minusSeconds(900), NOW.minusSeconds(400), NOW.minusSeconds(120)))
                .classification()).isEqualTo(DelayClassification.NO_DELAY);

        assertThat(service.classify(context(OrderStatus.ACCEPTED, PaymentStatus.SUCCEEDED, null, null,
                NOW.minusSeconds(500), null, null)).classification()).isEqualTo(DelayClassification.UNKNOWN);
        assertThat(service.classify(context(OrderStatus.READY, PaymentStatus.SUCCEEDED, null, null,
                NOW.minusSeconds(500), NOW.minusSeconds(400), null)).classification()).isEqualTo(DelayClassification.UNKNOWN);
        assertThat(service.classify(context(OrderStatus.PLACED, PaymentStatus.PENDING, null, null,
                null, null, null)).classification()).isEqualTo(DelayClassification.UNKNOWN);
        assertThat(service.classify(context(OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED, UUID.randomUUID(), null,
                NOW.minusSeconds(500), NOW.minusSeconds(400), NOW.minusSeconds(200), NOW.minusSeconds(100)))
                .classification()).isEqualTo(DelayClassification.UNKNOWN);

        OrderSupportContext fromHistory = new OrderSupportContext(
                UUID.randomUUID(), OrderStatus.READY, PaymentStatus.SUCCEEDED,
                new OrderSupportContext.RestaurantInfo("Test restaurant", 5, "READY"),
                null, null, null,
                new OrderSupportContext.OrderTimestamps(NOW.minusSeconds(900), NOW.minusSeconds(800), null, null, null, null),
                List.of(new OrderSupportContext.StatusHistoryEntry(
                        OrderStatus.ACCEPTED, OrderStatus.READY, NOW.minusSeconds(301), "Packed")),
                NOW);
        assertThat(service.classify(fromHistory).classification())
                .isEqualTo(DelayClassification.RIDER_ASSIGNMENT_DELAY);
    }

    private OrderSupportContext context(
            OrderStatus status,
            PaymentStatus paymentStatus,
            UUID riderId,
            Integer etaSeconds,
            Instant placedAt,
            Instant acceptedAt,
            Instant readyAt
    ) {
        return context(status, paymentStatus, riderId, etaSeconds, placedAt, acceptedAt, readyAt, null);
    }

    private OrderSupportContext context(
            OrderStatus status,
            PaymentStatus paymentStatus,
            UUID riderId,
            Integer etaSeconds,
            Instant placedAt,
            Instant acceptedAt,
            Instant readyAt,
            Instant pickedUpAt
    ) {
        return new OrderSupportContext(
                UUID.randomUUID(), status, paymentStatus,
                new OrderSupportContext.RestaurantInfo("Test restaurant", 5, "IN_PROGRESS_10_PERCENT"),
                riderId == null ? null : new OrderSupportContext.RiderInfo(riderId, RiderStatus.ONLINE),
                null, etaSeconds,
                new OrderSupportContext.OrderTimestamps(placedAt, acceptedAt, readyAt, pickedUpAt, null, null),
                List.of(), NOW);
    }
}
