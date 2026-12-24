package com.tomato.tomato_backend.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OrderStatusHistoryRepository;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.tracking.OrderTrackingService;
import com.tomato.tomato_backend.tracking.TrackingUpdate;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrderSupportToolServiceTest {

    private final UUID orderId = UUID.randomUUID();
    private final UUID customerId = UUID.randomUUID();
    private OrderRepository orders;
    private OrderStatusHistoryRepository history;
    private OrderTrackingService tracking;
    private Order order;
    private OrderSupportToolService service;

    @BeforeEach
    void setUp() {
        orders = mock(OrderRepository.class);
        history = mock(OrderStatusHistoryRepository.class);
        tracking = mock(OrderTrackingService.class);
        order = mock(Order.class);
        User customer = mock(User.class);
        Restaurant restaurant = mock(Restaurant.class);
        when(customer.getId()).thenReturn(customerId);
        when(restaurant.getName()).thenReturn("Tomato");
        when(restaurant.getAvgPrepMinutes()).thenReturn(15);
        when(order.getId()).thenReturn(orderId);
        when(order.getCustomer()).thenReturn(customer);
        when(order.getRestaurant()).thenReturn(restaurant);
        when(order.getStatus()).thenReturn(OrderStatus.ACCEPTED);
        when(order.getPaymentStatus()).thenReturn(PaymentStatus.SUCCEEDED);
        when(order.getAcceptedAt()).thenReturn(Instant.parse("2026-12-24T11:55:00Z"));
        when(order.getPlacedAt()).thenReturn(Instant.parse("2026-12-24T11:50:00Z"));
        when(orders.findWithDetailsById(orderId)).thenReturn(Optional.of(order));
        when(history.findByOrderIdOrderByCreatedAtAsc(orderId)).thenReturn(java.util.List.of());
        AuthPrincipal owner = new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER);
        when(tracking.getCurrentTracking(owner, orderId)).thenReturn(new TrackingUpdate(
                orderId, OrderStatus.ACCEPTED, null, null, null, Instant.parse("2026-12-24T12:00:00Z")));
        service = new OrderSupportToolService(orders, history, tracking, Clock.fixed(
                Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void customerCanLoadOnlyOwnActualOrderData() {
        OrderSupportContext context = service.getOrderContext(
                new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId);

        assertThat(context.status()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(context.paymentStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(context.restaurant().preparationProgress()).startsWith("IN_PROGRESS_");
    }

    @Test
    void anotherCustomerCannotInvokeOrderDataTool() {
        assertThatThrownBy(() -> service.getOrderContext(
                new AuthPrincipal(UUID.randomUUID(), "other@test", Role.CUSTOMER), orderId))
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode().name())
                .isEqualTo("FORBIDDEN");
    }

    @Test
    void adminCanAccessAndOtherRolesAreRejected() {
        AuthPrincipal admin = new AuthPrincipal(UUID.randomUUID(), "admin@test", Role.ADMIN);
        when(tracking.getCurrentTracking(admin, orderId)).thenReturn(new TrackingUpdate(
                orderId, OrderStatus.ACCEPTED, null, null, null, Instant.parse("2026-12-24T12:00:00Z")));

        assertThat(service.getOrderContext(admin, orderId).orderId()).isEqualTo(orderId);
        assertThatThrownBy(() -> service.getOrderContext(
                new AuthPrincipal(UUID.randomUUID(), "rider@test", Role.RIDER), orderId))
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode().name())
                .isEqualTo("FORBIDDEN");
        assertThatThrownBy(() -> service.getOrderContext(
                new AuthPrincipal(UUID.randomUUID(), "rest@test", Role.RESTAURANT), orderId))
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode().name())
                .isEqualTo("FORBIDDEN");
    }

    @Test
    void cancelledBeforeReadyDoesNotReportReadyPreparationProgress() {
        when(order.getStatus()).thenReturn(OrderStatus.CANCELLED);
        when(order.getReadyAt()).thenReturn(null);

        OrderSupportContext context = service.getOrderContext(
                new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId);

        assertThat(context.restaurant().preparationProgress()).isEqualTo("CANCELLED");
    }

    @Test
    void missingOrderThrowsNotFound() {
        UUID missingId = UUID.randomUUID();
        when(orders.findWithDetailsById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getOrderContext(
                new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), missingId))
                .isInstanceOf(ApiException.class)
                .extracting(error -> ((ApiException) error).getCode().name())
                .isEqualTo("NOT_FOUND");
    }
}
