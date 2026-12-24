package com.tomato.tomato_backend.dispatch.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "dispatch_offers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DispatchOffer {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "rider_id", nullable = false)
    private UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private DispatchOfferStatus status;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Column(name = "distance_meters", nullable = false)
    private double distanceMeters;

    @Column(name = "offered_at", nullable = false, updatable = false)
    private Instant offeredAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    public DispatchOffer(
            UUID id,
            UUID orderId,
            UUID riderId,
            int attemptNumber,
            double distanceMeters,
            Instant offeredAt,
            Instant expiresAt
    ) {
        this.id = id;
        this.orderId = orderId;
        this.riderId = riderId;
        this.status = DispatchOfferStatus.PENDING;
        this.attemptNumber = attemptNumber;
        this.distanceMeters = distanceMeters;
        this.offeredAt = offeredAt;
        this.expiresAt = expiresAt;
    }

    public boolean isExpiredAt(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public void accept(Instant now) {
        this.status = DispatchOfferStatus.ACCEPTED;
        this.respondedAt = now;
    }

    public void expire(Instant now) {
        this.status = DispatchOfferStatus.EXPIRED;
        this.respondedAt = now;
    }
}
