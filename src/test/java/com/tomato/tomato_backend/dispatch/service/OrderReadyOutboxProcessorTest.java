package com.tomato.tomato_backend.dispatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.tomato_backend.order.entity.OutboxEvent;
import com.tomato.tomato_backend.order.entity.OutboxStatus;
import com.tomato.tomato_backend.order.repository.OutboxEventRepository;
import com.tomato.tomato_backend.order.service.OrderService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(MockitoExtension.class)
class OrderReadyOutboxProcessorTest {

    @Mock private OutboxEventRepository outboxEventRepository;
    @Mock private DispatchService dispatchService;
    @Mock private PlatformTransactionManager transactionManager;

    private OrderReadyOutboxProcessor processor;
    private Instant now;
    private UUID eventId;
    private UUID orderId;
    private OutboxEvent event;

    @BeforeEach
    void setUp() {
        now = Instant.parse("2026-12-24T12:00:00Z");
        processor = new OrderReadyOutboxProcessor(
                outboxEventRepository, dispatchService, Clock.fixed(now, ZoneOffset.UTC), transactionManager);
        eventId = UUID.randomUUID();
        orderId = UUID.randomUUID();
        event = new OutboxEvent(eventId, "ORDER", orderId, OrderService.OUTBOX_EVENT_ORDER_READY, "{}", now);
        when(outboxEventRepository.findByIdForUpdate(eventId)).thenReturn(Optional.of(event));
    }

    @Test
    void leavesEventPendingWhenDispatchAsksToRetry() {
        when(dispatchService.dispatchOrder(orderId)).thenReturn(DispatchService.DispatchOutcome.RETRY_LATER);

        processor.process(eventId);

        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(event.getPublishedAt()).isNull();
    }

    @Test
    void publishesWhenAnOfferIsCreated() {
        when(dispatchService.dispatchOrder(orderId)).thenReturn(DispatchService.DispatchOutcome.OFFER_CREATED);

        processor.process(eventId);

        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(event.getPublishedAt()).isEqualTo(now);
    }

    @Test
    void publishesWhenTheOrderIsNoLongerRetryable() {
        when(dispatchService.dispatchOrder(orderId)).thenReturn(DispatchService.DispatchOutcome.COMPLETE);

        processor.process(eventId);

        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
    }

    @Test
    void doesNotDispatchAnEventThatIsAlreadyPublished() {
        event.markPublished(now.minusSeconds(5));

        processor.process(eventId);

        verify(dispatchService, never()).dispatchOrder(orderId);
        assertThat(event.getPublishedAt()).isEqualTo(now.minusSeconds(5));
    }
}
