package com.tomato.tomato_backend.payment.repository;

import com.tomato.tomato_backend.payment.entity.PaymentEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentEventRepository extends JpaRepository<PaymentEvent, UUID> {

    Optional<PaymentEvent> findByProviderEventId(String providerEventId);

    /**
     * Atomic insert-if-absent keyed on provider_event_id.
     * Prevents concurrent duplicate webhook deliveries from processing the same event twice.
     *
     * @return 1 if inserted (first delivery), 0 if provider_event_id already exists.
     */
    @Modifying
    @Query(value = """
            INSERT INTO payment_events (
                id, provider_event_id, order_id, event_type, amount, status, event_timestamp, received_at
            ) VALUES (
                :id, :providerEventId, :orderId, :eventType, :amount, :status, :eventTimestamp, :receivedAt
            )
            ON CONFLICT (provider_event_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("id") UUID id,
            @Param("providerEventId") String providerEventId,
            @Param("orderId") UUID orderId,
            @Param("eventType") String eventType,
            @Param("amount") BigDecimal amount,
            @Param("status") String status,
            @Param("eventTimestamp") Instant eventTimestamp,
            @Param("receivedAt") Instant receivedAt
    );
}
