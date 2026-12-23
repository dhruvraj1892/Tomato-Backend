package com.tomato.tomato_backend.order.entity;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.rider.entity.Rider;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Order {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "customer_id", nullable = false)
    private User customer;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "restaurant_id", nullable = false)
    private Restaurant restaurant;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "rider_id")
    private Rider rider;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false, length = 24)
    private PaymentStatus paymentStatus;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal total;

    @Column(name = "delivery_lat", nullable = false)
    private double deliveryLat;

    @Column(name = "delivery_lng", nullable = false)
    private double deliveryLng;

    @Column(name = "eta_seconds")
    private Integer etaSeconds;

    @Column(name = "delay_reason", length = 64)
    private String delayReason;

    @Column(name = "placed_at", nullable = false, updatable = false)
    private Instant placedAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "ready_at")
    private Instant readyAt;

    @Column(name = "picked_up_at")
    private Instant pickedUpAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Version
    @Column(nullable = false)
    private long version;

    public Order(
            UUID id,
            User customer,
            Restaurant restaurant,
            BigDecimal total,
            double deliveryLat,
            double deliveryLng,
            Instant placedAt
    ) {
        this.id = id;
        this.customer = customer;
        this.restaurant = restaurant;
        this.status = OrderStatus.PLACED;
        this.paymentStatus = PaymentStatus.PENDING;
        this.total = normalizeMoney(total);
        this.deliveryLat = deliveryLat;
        this.deliveryLng = deliveryLng;
        this.placedAt = placedAt;
    }

    public static BigDecimal normalizeMoney(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    public void applyTransition(OrderStatus target, Instant now) {
        this.status = target;
        switch (target) {
            case ACCEPTED -> this.acceptedAt = now;
            case READY -> this.readyAt = now;
            case PICKED_UP -> this.pickedUpAt = now;
            case DELIVERED -> {
                this.deliveredAt = now;
                this.etaSeconds = 0;
            }
            case CANCELLED -> {
                this.cancelledAt = now;
                this.etaSeconds = 0;
            }
            case PLACED -> throw new IllegalStateException("Cannot transition back to PLACED");
        }
    }

    public void markPaymentSucceeded(Instant acceptedAt) {
        this.paymentStatus = PaymentStatus.SUCCEEDED;
        applyTransition(OrderStatus.ACCEPTED, acceptedAt);
    }

    public void markPaymentFailed() {
        this.paymentStatus = PaymentStatus.FAILED;
    }

    public void assignRider(Rider rider) {
        this.rider = rider;
    }

    public void updateEtaSeconds(Integer etaSeconds) {
        this.etaSeconds = etaSeconds;
    }

    public void updateDelayReason(String delayReason) {
        this.delayReason = delayReason;
    }
}
