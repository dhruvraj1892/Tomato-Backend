package com.tomato.tomato_backend.dispatch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.dispatch.entity.DispatchOffer;
import com.tomato.tomato_backend.dispatch.entity.DispatchOfferStatus;
import com.tomato.tomato_backend.dispatch.repository.DispatchOfferRepository;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.OutboxStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OutboxEventRepository;
import com.tomato.tomato_backend.order.service.OrderService;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.rider.dto.NearbyRider;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import com.tomato.tomato_backend.rider.service.RiderLocationStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class DispatchServiceTest {

    @Mock private OrderRepository orderRepository;
    @Mock private RiderRepository riderRepository;
    @Mock private DispatchOfferRepository offerRepository;
    @Mock private OutboxEventRepository outboxEventRepository;
    @Mock private RiderLocationStore locationStore;

    private DispatchService service;
    private Instant now;
    private Order order;
    private UUID orderId;

    @BeforeEach
    void setUp() {
        now = Instant.parse("2026-12-24T12:00:00Z");
        service = new DispatchService(orderRepository, riderRepository, offerRepository, outboxEventRepository,
                locationStore, properties(), Clock.fixed(now, ZoneOffset.UTC));
        User customer = new User(UUID.randomUUID(), "customer@test", "hash", Role.CUSTOMER, now);
        User owner = new User(UUID.randomUUID(), "restaurant@test", "hash", Role.RESTAURANT, now);
        Restaurant restaurant = new Restaurant(UUID.randomUUID(), owner, "Restaurant", 12.9716, 77.5946, 15, true, now);
        orderId = UUID.randomUUID();
        order = new Order(orderId, customer, restaurant, new BigDecimal("10.00"), 12.98, 77.60, now);
        order.markPaymentSucceeded(now);
        order.applyTransition(OrderStatus.READY, now);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        lenient().when(offerRepository.findByOrderIdAndStatus(orderId, DispatchOfferStatus.PENDING))
                .thenReturn(Optional.empty());
        lenient().when(offerRepository.countByOrderId(orderId)).thenReturn(0L);
        lenient().when(offerRepository.findOfferedRiderIds(orderId)).thenReturn(List.of());
    }

    @Test
    void createsOfferForNearestEligibleOnlineRider() {
        UUID nearId = UUID.randomUUID();
        UUID farId = UUID.randomUUID();
        Rider near = rider(nearId, 2);
        when(locationStore.findNearbyOnlineRiders(eq(12.9716), eq(77.5946), eq(3000.0), eq(100)))
                .thenReturn(List.of(
                        new NearbyRider(nearId, 12.972, 77.595, 100.0, now),
                        new NearbyRider(farId, 12.980, 77.600, 800.0, now)));
        when(riderRepository.findById(nearId)).thenReturn(Optional.of(near));

        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.OFFER_CREATED);

        ArgumentCaptor<DispatchOffer> offer = ArgumentCaptor.forClass(DispatchOffer.class);
        verify(offerRepository).save(offer.capture());
        assertThat(offer.getValue().getRiderId()).isEqualTo(nearId);
        assertThat(offer.getValue().getDistanceMeters()).isEqualTo(100.0);
        assertThat(offer.getValue().getExpiresAt()).isEqualTo(now.plusSeconds(30));
    }

    @Test
    void skipsUnavailableRiderAndDoesNotDuplicatePendingOffer() {
        UUID unavailableId = UUID.randomUUID();
        UUID eligibleId = UUID.randomUUID();
        Rider unavailable = rider(unavailableId, 1);
        unavailable.incrementActiveOrders();
        Rider eligible = rider(eligibleId, 1);
        when(locationStore.findNearbyOnlineRiders(eq(12.9716), eq(77.5946), eq(3000.0), eq(100)))
                .thenReturn(List.of(
                        new NearbyRider(unavailableId, 0, 0, 10, now),
                        new NearbyRider(eligibleId, 0, 0, 20, now)));
        when(riderRepository.findById(unavailableId)).thenReturn(Optional.of(unavailable));
        when(riderRepository.findById(eligibleId)).thenReturn(Optional.of(eligible));

        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.OFFER_CREATED);

        ArgumentCaptor<DispatchOffer> offer = ArgumentCaptor.forClass(DispatchOffer.class);
        verify(offerRepository).save(offer.capture());
        assertThat(offer.getValue().getRiderId()).isEqualTo(eligibleId);
    }

    @Test
    void duplicateReadyProcessingDoesNotCreateAnotherActiveOffer() {
        when(offerRepository.findByOrderIdAndStatus(orderId, DispatchOfferStatus.PENDING))
                .thenReturn(Optional.of(org.mockito.Mockito.mock(DispatchOffer.class)));

        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.COMPLETE);

        verify(offerRepository, never()).save(any());
        verify(locationStore, never()).findNearbyOnlineRiders(any(Double.class), any(Double.class), any(Double.class), any(Integer.class));
        verify(outboxEventRepository, never()).save(any());
    }

    @Test
    void noEligibleRiderStaysRetryableWithoutAnotherOutboxRowWhenOneIsAlreadyPending() {
        when(locationStore.findNearbyOnlineRiders(anyDouble(), anyDouble(), anyDouble(), eq(100))).thenReturn(List.of());
        when(outboxEventRepository.existsByAggregateIdAndEventTypeAndStatus(
                orderId, OrderService.OUTBOX_EVENT_ORDER_READY, OutboxStatus.PENDING)).thenReturn(true);

        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.RETRY_LATER);

        verify(offerRepository, never()).save(any());
        verify(outboxEventRepository, never()).save(any());
    }

    @Test
    void noEligibleRiderInsertsOnePendingOutboxEventWhenNoneExists() {
        when(locationStore.findNearbyOnlineRiders(anyDouble(), anyDouble(), anyDouble(), eq(100))).thenReturn(List.of());
        when(outboxEventRepository.existsByAggregateIdAndEventTypeAndStatus(
                orderId, OrderService.OUTBOX_EVENT_ORDER_READY, OutboxStatus.PENDING)).thenReturn(false);

        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.RETRY_LATER);

        verify(outboxEventRepository).save(any());
        verify(offerRepository, never()).save(any());
    }

    @Test
    void cancelledOrAssignedOrderDoesNotRetry() {
        order.applyTransition(OrderStatus.CANCELLED, now);

        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.COMPLETE);

        order.assignRider(rider(UUID.randomUUID(), 1));
        order.applyTransition(OrderStatus.READY, now);
        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.COMPLETE);
        verify(outboxEventRepository, never()).save(any());
        verify(offerRepository, never()).save(any());
    }

    @Test
    void exhaustedOfferAttemptsDoNotScheduleAnotherRetry() {
        when(offerRepository.countByOrderId(orderId)).thenReturn(60L);

        assertThat(service.dispatchOrder(orderId)).isEqualTo(DispatchService.DispatchOutcome.COMPLETE);

        verify(outboxEventRepository, never()).save(any());
        verify(locationStore, never()).findNearbyOnlineRiders(anyDouble(), anyDouble(), anyDouble(), anyInt());
    }

    private Rider rider(UUID id, int capacity) {
        User user = new User(UUID.randomUUID(), id + "@test", "hash", Role.RIDER, now);
        Rider rider = new Rider(id, user, capacity, now);
        rider.updateLocation(12.9716, 77.5946, now);
        return rider;
    }

    private AppProperties properties() {
        return new AppProperties(
                new AppProperties.Jwt("test-jwt-secret-key-at-least-32-bytes-long", 3600, "tomato"),
                new AppProperties.Payment("secret", 300), new AppProperties.Eval(true),
                new AppProperties.Dispatch(30, 5, List.of(3000, 5000), 60),
                new AppProperties.Location(60, 15000, 6.94, 1.3),
                new AppProperties.Tracking(1000, 1000), new AppProperties.Support("none", "", "", ""));
    }
}
