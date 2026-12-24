package com.tomato.tomato_backend.rider.service;

import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.rider.dto.LocationUpdateResponse;
import com.tomato.tomato_backend.rider.dto.UpdateLocationRequest;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import com.tomato.tomato_backend.tracking.RiderLocationChangedEvent;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class RiderLocationService {

    private static final Logger log = LoggerFactory.getLogger(RiderLocationService.class);

    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final EntityManager entityManager;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;

    public RiderLocationService(
            RiderRepository riderRepository,
            RiderLocationStore locationStore,
            EntityManager entityManager,
            Clock clock,
            ApplicationEventPublisher eventPublisher
    ) {
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.entityManager = entityManager;
        this.clock = clock;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public LocationUpdateResponse updateLocation(
            AuthPrincipal principal,
            UUID riderId,
            UpdateLocationRequest request
    ) {
        if (principal.role() != Role.RIDER && principal.role() != Role.ADMIN) {
            throw ApiException.forbidden("Only riders or admins may update rider locations");
        }

        Rider rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> ApiException.notFound("Rider not found"));

        if (principal.role() == Role.RIDER && !rider.getUser().getId().equals(principal.userId())) {
            throw ApiException.forbidden("Riders may only update their own location");
        }

        Instant recordedAt = clock.instant();
        double lat = request.lat();
        double lng = request.lng();
        rider.updateLocation(lat, lng, recordedAt);
        entityManager.flush();

        long version = rider.getVersion();
        UUID persistedRiderId = rider.getId();
        scheduleRedisProjection(persistedRiderId, lat, lng, recordedAt, version);

        return new LocationUpdateResponse(
                persistedRiderId,
                rider.getLastLat(),
                rider.getLastLng(),
                rider.getStatus(),
                recordedAt);
    }

    private void scheduleRedisProjection(
            UUID riderId,
            double lat,
            double lng,
            Instant recordedAt,
            long version
    ) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("Rider location updates require an active transaction");
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    boolean accepted = locationStore.recordLocation(riderId, lat, lng, recordedAt, version);
                    if (!accepted) {
                        log.info(
                                "Skipped stale Redis location projection for rider {} version {}",
                                riderId,
                                version);
                    }
                } catch (RuntimeException ex) {
                    log.error(
                            "Failed to project rider {} location to Redis after PostgreSQL commit (version {}). "
                                    + "PostgreSQL remains the source of truth; the next successful ping will retry.",
                            riderId,
                            version,
                            ex);
                } finally {
                    // Tracking is driven from the durable committed update, not Redis success.
                    eventPublisher.publishEvent(new RiderLocationChangedEvent(riderId, lat, lng, recordedAt));
                }
            }
        });
    }
}
