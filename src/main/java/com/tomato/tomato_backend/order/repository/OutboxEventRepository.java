package com.tomato.tomato_backend.order.repository;

import com.tomato.tomato_backend.order.entity.OutboxEvent;
import com.tomato.tomato_backend.order.entity.OutboxStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {
    List<OutboxEvent> findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus status);

    boolean existsByAggregateIdAndEventTypeAndStatus(UUID aggregateId, String eventType, OutboxStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM OutboxEvent e WHERE e.id = :id")
    java.util.Optional<OutboxEvent> findByIdForUpdate(@Param("id") UUID id);
}
