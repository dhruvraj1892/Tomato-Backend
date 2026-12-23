package com.tomato.tomato_backend.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "payment_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentEvent {

    @Id
    private UUID id;

    @Column(name = "provider_event_id", nullable = false, unique = true)
    private String providerEventId;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(precision = 12, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private PaymentEventStatus status;

    @Column(name = "event_timestamp")
    private Instant eventTimestamp;

    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    public PaymentEvent(
            UUID id,
            String providerEventId,
            UUID orderId,
            String eventType,
            BigDecimal amount,
            PaymentEventStatus status,
            Instant eventTimestamp,
            Instant receivedAt
    ) {
        this.id = id;
        this.providerEventId = providerEventId;
        this.orderId = orderId;
        this.eventType = eventType;
        this.amount = amount;
        this.status = status;
        this.eventTimestamp = eventTimestamp;
        this.receivedAt = receivedAt;
    }
}
