package com.tomato.tomato_backend.support;

import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;

/**
 * Deterministic operational heuristics. These classifications identify likely causes from observed
 * timestamps, assignment, and tracking data; they never assert a root cause as certain.
 */
@Service
public class DelayClassificationService {

    private static final Duration PAYMENT_GRACE = Duration.ofMinutes(5);
    private static final Duration PREPARATION_GRACE = Duration.ofMinutes(5);
    private static final Duration ASSIGNMENT_GRACE = Duration.ofMinutes(5);
    private static final Duration PICKUP_GRACE = Duration.ofMinutes(10);
    private static final Duration DELIVERY_GRACE = Duration.ofMinutes(5);

    private final Clock clock;

    public DelayClassificationService(Clock clock) {
        this.clock = clock;
    }

    public DelayClassificationResult classify(OrderSupportContext context) {
        Instant now = clock.instant();
        OrderSupportContext.OrderTimestamps times = context.timestamps();

        if (context.status().isTerminal() && context.status() == OrderStatus.DELIVERED) {
            return result(context, DelayClassification.NO_DELAY, DelayConfidence.LOW,
                    "The order is already delivered; there is no current delivery delay.", now);
        }
        if (context.status() == OrderStatus.CANCELLED) {
            return result(context, DelayClassification.UNKNOWN, DelayConfidence.LOW,
                    "The order was cancelled, so current delay classification is unavailable.", now);
        }
        if (context.paymentStatus() == PaymentStatus.FAILED) {
            return result(context, DelayClassification.PAYMENT_DELAY, DelayConfidence.MEDIUM,
                    "Payment failed, so the order cannot proceed until payment is resolved.", now);
        }
        if (context.paymentStatus() == PaymentStatus.PENDING) {
            Instant placedAt = timestampOrHistory(context, times.placedAt(), OrderStatus.PLACED);
            if (placedAt == null) {
                return result(context, DelayClassification.UNKNOWN, DelayConfidence.LOW,
                        "Payment is pending, but the order placement timestamp is unavailable to assess delay.", now);
            }
            if (olderThan(placedAt, PAYMENT_GRACE, now)) {
                return result(context, DelayClassification.PAYMENT_DELAY, DelayConfidence.MEDIUM,
                        "Payment is still pending more than five minutes after the order was placed.", now);
            }
        }
        if (context.status() == OrderStatus.ACCEPTED) {
            Instant acceptedAt = timestampOrHistory(context, times.acceptedAt(), OrderStatus.ACCEPTED);
            if (acceptedAt == null) {
                return result(context, DelayClassification.UNKNOWN, DelayConfidence.LOW,
                        "The order is accepted, but the acceptance timestamp is unavailable to assess preparation delay.", now);
            }
            if (olderThan(acceptedAt, Duration.ofMinutes(
                    context.restaurant().averagePrepMinutes()).plus(PREPARATION_GRACE), now)) {
                return result(context, DelayClassification.RESTAURANT_PREPARATION_DELAY, DelayConfidence.MEDIUM,
                        "The order has exceeded the restaurant's average preparation time plus the grace period.", now);
            }
        }
        if (context.status() == OrderStatus.READY) {
            Instant readyAt = timestampOrHistory(context, times.readyAt(), OrderStatus.READY);
            if (readyAt == null) {
                return result(context, DelayClassification.UNKNOWN, DelayConfidence.LOW,
                        "The order is ready, but the ready timestamp is unavailable to assess assignment or pickup delay.", now);
            }
            if (context.rider() == null && olderThan(readyAt, ASSIGNMENT_GRACE, now)) {
                return result(context, DelayClassification.RIDER_ASSIGNMENT_DELAY, DelayConfidence.MEDIUM,
                        "The order has been ready without an assigned rider beyond the assignment grace period.", now);
            }
            if (context.rider() != null && olderThan(readyAt, PICKUP_GRACE, now)) {
                return result(context, DelayClassification.RIDER_PICKUP_DELAY, DelayConfidence.MEDIUM,
                        "A rider is assigned but the order has not been picked up within the pickup grace period.", now);
            }
        }
        if (context.status() == OrderStatus.PICKED_UP) {
            Instant pickedUpAt = timestampOrHistory(context, times.pickedUpAt(), OrderStatus.PICKED_UP);
            if (context.etaSeconds() == null || pickedUpAt == null) {
                return result(context, DelayClassification.UNKNOWN, DelayConfidence.LOW,
                        "The order is picked up, but current tracking data is insufficient to assess delivery delay.", now);
            }
            Duration expectedTravel = Duration.ofSeconds(context.etaSeconds()).plus(DELIVERY_GRACE);
            if (olderThan(pickedUpAt, expectedTravel, now)) {
                return result(context, DelayClassification.DELIVERY_DELAY, DelayConfidence.LOW,
                        "Time since pickup exceeds the current estimated travel time plus the delivery grace period.", now);
            }
        }
        return result(context, DelayClassification.NO_DELAY, DelayConfidence.LOW,
                "Current order and tracking data do not show a delay beyond the configured grace periods.", now);
    }

    private Instant timestampOrHistory(OrderSupportContext context, Instant direct, OrderStatus status) {
        if (direct != null) {
            return direct;
        }
        if (context.statusHistory() == null) {
            return null;
        }
        return context.statusHistory().stream()
                .filter(entry -> entry.to() == status && entry.occurredAt() != null)
                .map(OrderSupportContext.StatusHistoryEntry::occurredAt)
                .findFirst()
                .orElse(null);
    }

    private boolean olderThan(Instant timestamp, Duration threshold, Instant now) {
        return timestamp != null && !timestamp.plus(threshold).isAfter(now);
    }

    private DelayClassificationResult result(
            OrderSupportContext context,
            DelayClassification classification,
            DelayConfidence confidence,
            String explanation,
            Instant evaluatedAt
    ) {
        return new DelayClassificationResult(context.orderId(), classification, confidence, explanation, evaluatedAt);
    }
}
