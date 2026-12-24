package com.tomato.tomato_backend.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.service.RiderLocationStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.geo.Point;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class OrderTrackingServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    private final UUID orderId = UUID.randomUUID();
    private final UUID customerId = UUID.randomUUID();
    private final UUID restaurantOwnerId = UUID.randomUUID();
    private final UUID riderUserId = UUID.randomUUID();
    private final UUID riderId = UUID.randomUUID();

    private OrderRepository orders;
    private RiderLocationStore locations;
    private OrderTrackingHub hub;
    private OrderTrackingService service;
    private AtomicReference<Order> currentOrder;

    @BeforeEach
    void setUp() {
        orders = mock(OrderRepository.class);
        locations = mock(RiderLocationStore.class);
        hub = new OrderTrackingHub(60_000);
        AppProperties properties = new AppProperties(
                null, null, null, null,
                new AppProperties.Location(60, 15_000, 10.0, 1.0),
                new AppProperties.Tracking(60_000, 15_000), null);
        service = new OrderTrackingService(orders, locations, hub, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        currentOrder = new AtomicReference<>(order(OrderStatus.READY, false));
        when(orders.findWithDetailsById(orderId)).thenAnswer(ignored -> Optional.of(currentOrder.get()));
    }

    @Test
    void onlyOrderParticipantsAndAdminsCanStartTracking() {
        assertThat(service.track(new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId)).isNotNull();
        assertThat(service.track(new AuthPrincipal(restaurantOwnerId, "restaurant@test", Role.RESTAURANT), orderId)).isNotNull();
        assertThat(service.track(new AuthPrincipal(UUID.randomUUID(), "admin@test", Role.ADMIN), orderId)).isNotNull();

        assertThatThrownBy(() -> service.track(new AuthPrincipal(UUID.randomUUID(), "other@test", Role.CUSTOMER), orderId))
                .isInstanceOf(ApiException.class)
                .extracting(exception -> ((ApiException) exception).getCode().name())
                .isEqualTo("FORBIDDEN");
        assertThatThrownBy(() -> service.track(new AuthPrincipal(riderUserId, "rider@test", Role.RIDER), orderId))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void unassignedOrderStartsWithNoRiderLocationOrEta() {
        service.track(new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId);

        TrackingUpdate update = hub.latestUpdate(orderId).orElseThrow();
        assertThat(update.riderId()).isNull();
        assertThat(update.riderLocation()).isNull();
        assertThat(update.etaSeconds()).isNull();
        assertThat(update.timestamp()).isEqualTo(NOW);
    }

    @Test
    void assignedRiderGetsLocationAndEtaAndSubsequentLocationIsLive() {
        currentOrder.set(order(OrderStatus.PICKED_UP, true));
        when(locations.getLastLocation(riderId)).thenReturn(Optional.of(new Point(77.6000, 12.9800)));
        when(locations.getLastSeenAt(riderId)).thenReturn(Optional.of(NOW.minusSeconds(5)));

        service.track(new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId);
        TrackingUpdate initial = hub.latestUpdate(orderId).orElseThrow();
        assertThat(initial.riderId()).isEqualTo(riderId);
        assertThat(initial.riderLocation().lat()).isEqualTo(12.9800);
        assertThat(initial.etaSeconds()).isPositive();

        Instant nextPing = NOW.plusSeconds(10);
        service.onRiderLocationChanged(new RiderLocationChangedEvent(riderId, 12.9850, 77.6050, nextPing));
        TrackingUpdate live = hub.latestUpdate(orderId).orElseThrow();
        assertThat(live.riderLocation().lat()).isEqualTo(12.9850);
        assertThat(live.riderLocation().lng()).isEqualTo(77.6050);
        assertThat(live.timestamp()).isEqualTo(nextPing);
        assertThat(live.etaSeconds()).isPositive();
    }

    @Test
    void statusEventsRefreshTheLiveTrackingState() {
        service.track(new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId);
        currentOrder.set(order(OrderStatus.CANCELLED, false));

        service.onOrderStatusChanged(new OrderStatusChangedEvent(orderId, NOW.plusSeconds(3)));

        // Terminal events are delivered and then the hub releases its subscriptions/state.
        assertThat(hub.subscriptionCount(orderId)).isZero();
        assertThat(hub.latestUpdate(orderId)).isEmpty();
    }

    @Test
    void etaIsNullWhenTheAssignedRiderHasNoLocation() {
        currentOrder.set(order(OrderStatus.PICKED_UP, true));
        when(locations.getLastLocation(riderId)).thenReturn(Optional.empty());
        when(locations.getLastSeenAt(riderId)).thenReturn(Optional.empty());

        service.track(new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId);

        TrackingUpdate update = hub.latestUpdate(orderId).orElseThrow();
        assertThat(update.riderLocation()).isNull();
        assertThat(update.etaSeconds()).isNull();
    }

    @Test
    void completedEmitterRemovesItsSubscription() {
        SseEmitter emitter = service.track(new AuthPrincipal(customerId, "customer@test", Role.CUSTOMER), orderId);
        assertThat(hub.subscriptionCount(orderId)).isEqualTo(1);

        emitter.complete();

        assertThat(hub.subscriptionCount(orderId)).isZero();
        assertThat(hub.latestUpdate(orderId)).isEmpty();
    }

    private Order order(OrderStatus status, boolean assigned) {
        User customer = mock(User.class);
        when(customer.getId()).thenReturn(customerId);
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(restaurantOwnerId);
        Restaurant restaurant = mock(Restaurant.class);
        when(restaurant.getOwnerUser()).thenReturn(owner);
        when(restaurant.getLat()).thenReturn(12.9716);
        when(restaurant.getLng()).thenReturn(77.5946);

        Order order = mock(Order.class);
        when(order.getId()).thenReturn(orderId);
        when(order.getCustomer()).thenReturn(customer);
        when(order.getRestaurant()).thenReturn(restaurant);
        when(order.getStatus()).thenReturn(status);
        when(order.getDeliveryLat()).thenReturn(12.9900);
        when(order.getDeliveryLng()).thenReturn(77.6100);
        if (assigned) {
            User riderUser = mock(User.class);
            when(riderUser.getId()).thenReturn(riderUserId);
            Rider rider = mock(Rider.class);
            when(rider.getId()).thenReturn(riderId);
            when(rider.getUser()).thenReturn(riderUser);
            when(order.getRider()).thenReturn(rider);
        }
        return order;
    }
}
