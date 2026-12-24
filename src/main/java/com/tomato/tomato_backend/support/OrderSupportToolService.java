package com.tomato.tomato_backend.support;

import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.OrderStatusHistory;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OrderStatusHistoryRepository;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.tracking.OrderTrackingService;
import com.tomato.tomato_backend.tracking.TrackingUpdate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The sole backend tool that makes order data available to support. */
@Service
public class OrderSupportToolService {

    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final OrderTrackingService trackingService;
    private final Clock clock;

    public OrderSupportToolService(
            OrderRepository orderRepository,
            OrderStatusHistoryRepository historyRepository,
            OrderTrackingService trackingService,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.historyRepository = historyRepository;
        this.trackingService = trackingService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public OrderSupportContext getOrderContext(AuthPrincipal principal, UUID orderId) {
        Order order = orderRepository.findWithDetailsById(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found"));
        assertSupportAccess(principal, order);
        TrackingUpdate tracking = trackingService.getCurrentTracking(principal, orderId);
        Instant observedAt = clock.instant();

        Rider rider = order.getRider();
        return new OrderSupportContext(
                order.getId(),
                order.getStatus(),
                order.getPaymentStatus(),
                new OrderSupportContext.RestaurantInfo(
                        order.getRestaurant().getName(),
                        order.getRestaurant().getAvgPrepMinutes(),
                        preparationProgress(order, observedAt)),
                rider == null ? null : new OrderSupportContext.RiderInfo(rider.getId(), rider.getStatus()),
                tracking.riderLocation(),
                tracking.etaSeconds(),
                new OrderSupportContext.OrderTimestamps(
                        order.getPlacedAt(), order.getAcceptedAt(), order.getReadyAt(), order.getPickedUpAt(),
                        order.getDeliveredAt(), order.getCancelledAt()),
                historyRepository.findByOrderIdOrderByCreatedAtAsc(orderId).stream()
                        .map(this::historyEntry)
                        .toList(),
                observedAt);
    }

    private void assertSupportAccess(AuthPrincipal principal, Order order) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        if (principal.role() != Role.CUSTOMER || !order.getCustomer().getId().equals(principal.userId())) {
            throw ApiException.forbidden("Customers may only access support for their own orders");
        }
    }

    private String preparationProgress(Order order, Instant now) {
        if (order.getReadyAt() != null) {
            return "READY";
        }
        if (order.getStatus() == OrderStatus.CANCELLED) {
            return "CANCELLED";
        }
        if (order.getStatus().ordinal() >= OrderStatus.READY.ordinal()) {
            return "READY";
        }
        if (order.getAcceptedAt() == null) {
            return "NOT_STARTED";
        }
        long elapsedSeconds = Math.max(0, Duration.between(order.getAcceptedAt(), now).toSeconds());
        long expectedSeconds = Math.max(1, order.getRestaurant().getAvgPrepMinutes() * 60L);
        int percent = (int) Math.min(99, (elapsedSeconds * 100) / expectedSeconds);
        return "IN_PROGRESS_" + percent + "_PERCENT";
    }

    private OrderSupportContext.StatusHistoryEntry historyEntry(OrderStatusHistory history) {
        return new OrderSupportContext.StatusHistoryEntry(
                history.getFromStatus(), history.getToStatus(), history.getCreatedAt(), history.getReason());
    }
}
