package com.tomato.tomato_backend.tracking;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Process-local SSE registry. Updates are pushed by committed domain events; it deliberately
 * performs no polling. A disconnected emitter is removed by callbacks and on send failures.
 */
@Component
public class OrderTrackingHub {

    private static final Logger log = LoggerFactory.getLogger(OrderTrackingHub.class);

    private final long emitterTimeoutMs;
    private final AtomicLong sequence = new AtomicLong();
    private final ConcurrentMap<UUID, ConcurrentMap<Long, Subscription>> subscriptions = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, TrackingState> states = new ConcurrentHashMap<>();

    public OrderTrackingHub(@Value("${app.tracking.emitter-timeout-ms:1800000}") long emitterTimeoutMs) {
        if (emitterTimeoutMs <= 0) {
            throw new IllegalStateException("app.tracking.emitter-timeout-ms must be positive");
        }
        this.emitterTimeoutMs = emitterTimeoutMs;
    }

    public SseEmitter subscribe(TrackingState state) {
        long subscriptionId = sequence.incrementAndGet();
        SseEmitter emitter = new TrackingEmitter(state.orderId(), subscriptionId);
        Subscription subscription = new Subscription(emitter, state.riderId());
        subscriptions.computeIfAbsent(state.orderId(), ignored -> new ConcurrentHashMap<>())
                .put(subscriptionId, subscription);
        states.put(state.orderId(), state);

        emitter.onCompletion(() -> remove(state.orderId(), subscriptionId));
        emitter.onTimeout(() -> {
            remove(state.orderId(), subscriptionId);
            emitter.complete();
        });
        emitter.onError(ignored -> remove(state.orderId(), subscriptionId));

        send(state.orderId(), subscriptionId, subscription, "tracking", TrackingUpdate.from(state));
        if (state.status().isTerminal()) {
            completeOrder(state.orderId());
        }
        return emitter;
    }

    public void publish(TrackingState state, String eventName) {
        states.put(state.orderId(), state);
        ConcurrentMap<Long, Subscription> orderSubscriptions = subscriptions.get(state.orderId());
        if (orderSubscriptions == null) {
            return;
        }
        TrackingUpdate update = TrackingUpdate.from(state);
        orderSubscriptions.forEach((subscriptionId, subscription) -> {
            subscription.riderId = state.riderId();
            send(state.orderId(), subscriptionId, subscription, eventName, update);
        });
        if (state.status().isTerminal()) {
            completeOrder(state.orderId());
        }
    }

    public Collection<TrackingState> statesForRider(UUID riderId) {
        return states.values().stream()
                .filter(state -> riderId.equals(state.riderId()))
                .toList();
    }

    public int subscriptionCount(UUID orderId) {
        Map<Long, Subscription> orderSubscriptions = subscriptions.get(orderId);
        return orderSubscriptions == null ? 0 : orderSubscriptions.size();
    }

    /** Exposes the last state for focused unit tests and operational diagnostics. */
    public Optional<TrackingUpdate> latestUpdate(UUID orderId) {
        return Optional.ofNullable(states.get(orderId)).map(TrackingUpdate::from);
    }

    @Scheduled(fixedDelayString = "${app.tracking.heartbeat-interval-ms:15000}")
    void sendHeartbeats() {
        subscriptions.forEach((orderId, orderSubscriptions) -> orderSubscriptions.forEach((subscriptionId, subscription) ->
                send(orderId, subscriptionId, subscription, "heartbeat", Map.of())));
    }

    private void send(UUID orderId, long subscriptionId, Subscription subscription, String eventName, Object payload) {
        try {
            subscription.emitter.send(SseEmitter.event().name(eventName).data(payload));
        } catch (IOException | IllegalStateException ex) {
            log.debug("Removing closed tracking subscription for order {}", orderId, ex);
            remove(orderId, subscriptionId);
        }
    }

    private void completeOrder(UUID orderId) {
        ConcurrentMap<Long, Subscription> removed = subscriptions.remove(orderId);
        states.remove(orderId);
        if (removed != null) {
            removed.values().forEach(subscription -> subscription.emitter.complete());
        }
    }

    private void remove(UUID orderId, long subscriptionId) {
        subscriptions.computeIfPresent(orderId, (ignored, orderSubscriptions) -> {
            orderSubscriptions.remove(subscriptionId);
            return orderSubscriptions.isEmpty() ? null : orderSubscriptions;
        });
        if (!subscriptions.containsKey(orderId)) {
            states.remove(orderId);
        }
    }

    private static final class Subscription {
        private final SseEmitter emitter;
        private volatile UUID riderId;

        private Subscription(SseEmitter emitter, UUID riderId) {
            this.emitter = emitter;
            this.riderId = riderId;
        }
    }

    /** Also removes a subscription when application code completes the emitter in a test or shutdown path. */
    private final class TrackingEmitter extends SseEmitter {
        private final UUID orderId;
        private final long subscriptionId;

        private TrackingEmitter(UUID orderId, long subscriptionId) {
            super(emitterTimeoutMs);
            this.orderId = orderId;
            this.subscriptionId = subscriptionId;
        }

        @Override
        public void complete() {
            super.complete();
            remove(orderId, subscriptionId);
        }

        @Override
        public void completeWithError(Throwable ex) {
            super.completeWithError(ex);
            remove(orderId, subscriptionId);
        }
    }
}
