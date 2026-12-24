package com.tomato.tomato_backend.dispatch.service;

import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.dispatch.entity.DispatchOffer;
import com.tomato.tomato_backend.dispatch.entity.DispatchOfferStatus;
import com.tomato.tomato_backend.dispatch.repository.DispatchOfferRepository;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.rider.dto.NearbyRider;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.entity.RiderStatus;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import com.tomato.tomato_backend.rider.service.RiderLocationStore;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DispatchService {

    private static final int CANDIDATE_LIMIT = 100;

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final DispatchOfferRepository offerRepository;
    private final RiderLocationStore locationStore;
    private final AppProperties properties;
    private final Clock clock;

    public DispatchService(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            DispatchOfferRepository offerRepository,
            RiderLocationStore locationStore,
            AppProperties properties,
            Clock clock
    ) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.offerRepository = offerRepository;
        this.locationStore = locationStore;
        this.properties = properties;
        this.clock = clock;
    }

    /** Creates at most one active offer for a READY, unassigned order. Safe for duplicate events. */
    @Transactional
    public void dispatchOrder(UUID orderId) {
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getRider() != null) {
            return;
        }
        if (offerRepository.findByOrderIdAndStatus(orderId, DispatchOfferStatus.PENDING).isPresent()) {
            return;
        }

        int attempt = Math.toIntExact(offerRepository.countByOrderId(orderId)) + 1;
        if (attempt > properties.dispatch().maxRetries()) {
            return;
        }

        Set<UUID> previouslyOffered = new HashSet<>(offerRepository.findOfferedRiderIds(orderId));
        NearbyRider candidate = findEligibleRider(order, previouslyOffered);
        if (candidate == null) {
            return;
        }

        Instant now = clock.instant();
        offerRepository.save(new DispatchOffer(
                UUID.randomUUID(),
                orderId,
                candidate.riderId(),
                attempt,
                candidate.distanceMeters(),
                now,
                now.plusSeconds(properties.dispatch().offerTimeoutSeconds())));
    }

    private NearbyRider findEligibleRider(Order order, Set<UUID> previouslyOffered) {
        for (Integer radiusMeters : properties.dispatch().radiiMeters()) {
            if (radiusMeters == null || radiusMeters <= 0) {
                continue;
            }
            List<NearbyRider> nearby = locationStore.findNearbyOnlineRiders(
                    order.getRestaurant().getLat(), order.getRestaurant().getLng(), radiusMeters, CANDIDATE_LIMIT);
            for (NearbyRider candidate : nearby) {
                if (previouslyOffered.contains(candidate.riderId())) {
                    continue;
                }
                Rider rider = riderRepository.findById(candidate.riderId()).orElse(null);
                if (rider != null && rider.getStatus() == RiderStatus.ONLINE && rider.hasAvailableCapacity()) {
                    return candidate;
                }
            }
        }
        return null;
    }
}
