package com.tomato.tomato_backend.order.repository;

import com.tomato.tomato_backend.order.entity.OutboxEvent;
import com.tomato.tomato_backend.order.entity.OutboxStatus;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {
    List<OutboxEvent> findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus status);
}
