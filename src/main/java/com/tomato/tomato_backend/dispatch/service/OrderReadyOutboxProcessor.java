package com.tomato.tomato_backend.dispatch.service;

import com.tomato.tomato_backend.order.entity.OutboxEvent;
import com.tomato.tomato_backend.order.entity.OutboxStatus;
import com.tomato.tomato_backend.order.repository.OutboxEventRepository;
import com.tomato.tomato_backend.order.service.OrderService;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Polls the existing transactional outbox; duplicate delivery is harmless in DispatchService. */
@Service
@ConditionalOnProperty(name = "app.dispatch.enabled", havingValue = "true", matchIfMissing = true)
public class OrderReadyOutboxProcessor {

    private final OutboxEventRepository outboxEventRepository;
    private final DispatchService dispatchService;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;

    public OrderReadyOutboxProcessor(
            OutboxEventRepository outboxEventRepository,
            DispatchService dispatchService,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.dispatchService = dispatchService;
        this.clock = clock;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${app.dispatch.retry-delay-seconds:5}s")
    public void publishPendingOrderReadyEvents() {
        List<UUID> ids = outboxEventRepository.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)
                .stream()
                .map(OutboxEvent::getId)
                .toList();
        for (UUID id : ids) {
            transactionTemplate.executeWithoutResult(status -> process(id));
        }
    }

    @Transactional
    public void process(UUID eventId) {
        OutboxEvent event = outboxEventRepository.findByIdForUpdate(eventId).orElse(null);
        if (event == null || event.getStatus() != OutboxStatus.PENDING) {
            return;
        }
        if (OrderService.OUTBOX_EVENT_ORDER_READY.equals(event.getEventType())) {
            dispatchService.dispatchOrder(event.getAggregateId());
        }
        event.markPublished(clock.instant());
    }
}
