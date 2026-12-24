package com.tomato.tomato_backend.dispatch.service;

import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.dispatch.dto.RiderOffersResponse;
import com.tomato.tomato_backend.dispatch.entity.DispatchOffer;
import com.tomato.tomato_backend.dispatch.entity.DispatchOfferStatus;
import com.tomato.tomato_backend.dispatch.repository.DispatchOfferRepository;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import com.tomato.tomato_backend.tracking.OrderRiderAssignedEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RiderOfferService {

    private final RiderRepository riderRepository;
    private final OrderRepository orderRepository;
    private final DispatchOfferRepository offerRepository;
    private final DispatchService dispatchService;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;

    public RiderOfferService(
            RiderRepository riderRepository,
            OrderRepository orderRepository,
            DispatchOfferRepository offerRepository,
            DispatchService dispatchService,
            Clock clock,
            ApplicationEventPublisher eventPublisher
    ) {
        this.riderRepository = riderRepository;
        this.orderRepository = orderRepository;
        this.offerRepository = offerRepository;
        this.dispatchService = dispatchService;
        this.clock = clock;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public RiderOffersResponse getOffers(AuthPrincipal principal, UUID riderId) {
        assertCanActForRider(principal, riderId);
        Instant now = clock.instant();
        return new RiderOffersResponse(offerRepository
                .findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtAsc(riderId, DispatchOfferStatus.PENDING, now)
                .stream()
                .map(offer -> new RiderOffersResponse.Offer(offer.getId(), offer.getOrderId()))
                .toList());
    }

    /**
     * Locks rider then order, matching the lock ordering used by order lifecycle changes.
     * ApiException is intentionally not rolled back: an expired offer is durably expired and
     * immediately retried before the caller receives its 409 response.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public void acceptOffer(AuthPrincipal principal, UUID riderId, UUID offerId) {
        assertRiderOrAdmin(principal);
        DispatchOffer snapshot = offerRepository.findById(offerId)
                .orElseThrow(() -> ApiException.notFound("Dispatch offer not found"));
        if (!snapshot.getRiderId().equals(riderId)) {
            throw ApiException.forbidden("Offer belongs to another rider");
        }

        Rider rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> ApiException.notFound("Rider not found"));
        assertPrincipalOwnsLockedRider(principal, rider);
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> ApiException.notFound("Dispatch offer not found"));
        Order order = orderRepository.findByIdForUpdate(snapshot.getOrderId())
                .orElseThrow(() -> ApiException.notFound("Order not found"));
        Instant now = clock.instant();

        if (offer.getStatus() != DispatchOfferStatus.PENDING) {
            throw ApiException.conflict(ErrorCode.OFFER_NOT_AVAILABLE, "Offer is no longer available");
        }
        if (offer.isExpiredAt(now)) {
            offer.expire(now);
            dispatchService.dispatchOrder(order.getId());
            throw ApiException.conflict(ErrorCode.OFFER_EXPIRED, "Offer has expired");
        }
        if (order.getStatus() != OrderStatus.READY || order.getRider() != null) {
            throw ApiException.conflict(ErrorCode.ORDER_ALREADY_ASSIGNED, "Order is no longer eligible for dispatch");
        }
        if (!rider.hasAvailableCapacity()) {
            throw ApiException.conflict(ErrorCode.RIDER_CAPACITY_EXCEEDED, "Rider has reached capacity");
        }

        rider.incrementActiveOrders();
        order.assignRider(rider);
        offer.accept(now);
        eventPublisher.publishEvent(new OrderRiderAssignedEvent(order.getId(), rider.getId(), now));
    }

    private void assertCanActForRider(AuthPrincipal principal, UUID riderId) {
        assertRiderOrAdmin(principal);
        if (principal.role() == Role.RIDER) {
            Rider rider = riderRepository.findWithUserById(riderId)
                    .orElseThrow(() -> ApiException.notFound("Rider not found"));
            assertPrincipalOwnsLockedRider(principal, rider);
        }
    }

    private void assertRiderOrAdmin(AuthPrincipal principal) {
        if (principal.role() != Role.RIDER && principal.role() != Role.ADMIN) {
            throw ApiException.forbidden("Only riders or admins may access rider offers");
        }
    }

    private void assertPrincipalOwnsLockedRider(AuthPrincipal principal, Rider rider) {
        if (principal.role() == Role.RIDER && !rider.getUser().getId().equals(principal.userId())) {
            throw ApiException.forbidden("Riders may only access their own offers");
        }
    }
}
