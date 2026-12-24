package com.tomato.tomato_backend.tracking;

import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.rider.service.RiderLocationStore;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Opens authorized tracking streams and converts committed order/rider events to SSE updates.
 *
 * <p>ETA uses a great-circle (Haversine) distance multiplied by {@code app.location.road-factor}
 * to approximate road distance, divided by {@code app.location.city-speed-mps}, rounded up to a
 * whole second. Before pickup it includes rider-to-restaurant plus restaurant-to-customer; after
 * pickup it includes rider-to-customer only. A null ETA is deliberately emitted if no current
 * rider location is available. Terminal orders emit an ETA of zero.</p>
 */
@Service
public class OrderTrackingService {

    private static final double EARTH_RADIUS_METERS = 6_371_000.0;

    private final OrderRepository orderRepository;
    private final RiderLocationStore locationStore;
    private final OrderTrackingHub hub;
    private final AppProperties properties;
    private final Clock clock;

    public OrderTrackingService(
            OrderRepository orderRepository,
            RiderLocationStore locationStore,
            OrderTrackingHub hub,
            AppProperties properties,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.locationStore = locationStore;
        this.hub = hub;
        this.properties = properties;
        this.clock = clock;
    }

    public SseEmitter track(AuthPrincipal principal, UUID orderId) {
        Order order = orderRepository.findWithDetailsById(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found"));
        if (!canTrack(principal, order)) {
            throw ApiException.forbidden("You do not have permission to track this order");
        }
        return hub.subscribe(stateFor(order, clock.instant()));
    }

    /** Returns the same current, calculated tracking data used to initialize an SSE stream. */
    public TrackingUpdate getCurrentTracking(AuthPrincipal principal, UUID orderId) {
        Order order = orderRepository.findWithDetailsById(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found"));
        if (!canTrack(principal, order)) {
            throw ApiException.forbidden("You do not have permission to track this order");
        }
        return TrackingUpdate.from(stateFor(order, clock.instant()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        publishCurrentOrder(event.orderId(), "order-status", event.occurredAt());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderRiderAssigned(OrderRiderAssignedEvent event) {
        publishCurrentOrder(event.orderId(), "rider-assigned", event.occurredAt());
    }

    /** Location projections are published only after the durable rider update committed. */
    @EventListener
    public void onRiderLocationChanged(RiderLocationChangedEvent event) {
        RiderLocation location = new RiderLocation(event.lat(), event.lng(), event.recordedAt());
        for (TrackingState state : hub.statesForRider(event.riderId())) {
            Integer eta = calculateEtaSeconds(state.status(), state.restaurantLat(), state.restaurantLng(),
                    state.deliveryLat(), state.deliveryLng(), location);
            hub.publish(state.withLocation(location, eta, event.recordedAt()), "rider-location");
        }
    }

    private void publishCurrentOrder(UUID orderId, String eventName, Instant occurredAt) {
        if (hub.subscriptionCount(orderId) == 0) {
            return;
        }
        orderRepository.findWithDetailsById(orderId)
                .ifPresent(order -> hub.publish(stateFor(order, occurredAt), eventName));
    }

    private TrackingState stateFor(Order order, Instant timestamp) {
        RiderLocation location = currentLocation(order);
        Integer eta = calculateEtaSeconds(
                order.getStatus(),
                order.getRestaurant().getLat(), order.getRestaurant().getLng(),
                order.getDeliveryLat(), order.getDeliveryLng(), location);
        return new TrackingState(
                order.getId(),
                order.getStatus(),
                order.getRider() == null ? null : order.getRider().getId(),
                order.getRestaurant().getLat(), order.getRestaurant().getLng(),
                order.getDeliveryLat(), order.getDeliveryLng(),
                location,
                eta,
                timestamp);
    }

    private RiderLocation currentLocation(Order order) {
        if (order.getRider() == null) {
            return null;
        }
        UUID riderId = order.getRider().getId();
        Optional<org.springframework.data.geo.Point> point = locationStore.getLastLocation(riderId);
        Optional<Instant> seenAt = locationStore.getLastSeenAt(riderId);
        if (point.isPresent() && seenAt.isPresent()) {
            return new RiderLocation(point.get().getY(), point.get().getX(), seenAt.get());
        }

        // PostgreSQL is the durable source of truth if Redis was temporarily unavailable.
        if (order.getRider().getLastLat() != null && order.getRider().getLastLng() != null
                && order.getRider().getLastSeenAt() != null) {
            return new RiderLocation(
                    order.getRider().getLastLat(), order.getRider().getLastLng(), order.getRider().getLastSeenAt());
        }
        return null;
    }

    private Integer calculateEtaSeconds(
            OrderStatus status,
            double restaurantLat,
            double restaurantLng,
            double deliveryLat,
            double deliveryLng,
            RiderLocation location
    ) {
        if (status.isTerminal()) {
            return 0;
        }
        if (location == null) {
            return null;
        }
        double distance = status == OrderStatus.PICKED_UP
                ? haversineMeters(location.lat(), location.lng(), deliveryLat, deliveryLng)
                : haversineMeters(location.lat(), location.lng(), restaurantLat, restaurantLng)
                        + haversineMeters(restaurantLat, restaurantLng, deliveryLat, deliveryLng);
        AppProperties.Location locationProperties = properties.location();
        if (locationProperties == null || locationProperties.citySpeedMps() <= 0 || locationProperties.roadFactor() <= 0) {
            throw new IllegalStateException("app.location.city-speed-mps and app.location.road-factor must be positive");
        }
        return Math.toIntExact((long) Math.ceil((distance * locationProperties.roadFactor())
                / locationProperties.citySpeedMps()));
    }

    static double haversineMeters(double fromLat, double fromLng, double toLat, double toLng) {
        double latRadians = Math.toRadians(toLat - fromLat);
        double lngRadians = Math.toRadians(toLng - fromLng);
        double a = Math.sin(latRadians / 2) * Math.sin(latRadians / 2)
                + Math.cos(Math.toRadians(fromLat)) * Math.cos(Math.toRadians(toLat))
                * Math.sin(lngRadians / 2) * Math.sin(lngRadians / 2);
        return EARTH_RADIUS_METERS * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private boolean canTrack(AuthPrincipal principal, Order order) {
        return switch (principal.role()) {
            case ADMIN -> true;
            case CUSTOMER -> order.getCustomer().getId().equals(principal.userId());
            case RESTAURANT -> order.getRestaurant().getOwnerUser().getId().equals(principal.userId());
            case RIDER -> order.getRider() != null && order.getRider().getUser().getId().equals(principal.userId());
        };
    }
}
