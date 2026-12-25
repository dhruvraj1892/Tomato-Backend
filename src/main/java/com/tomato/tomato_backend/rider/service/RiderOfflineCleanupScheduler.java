package com.tomato.tomato_backend.rider.service;

import com.tomato.tomato_backend.rider.repository.RiderRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Periodically evicts riders silent past {@code app.location.offline-threshold-seconds}.
 * Both Redis eviction (atomic Lua score check) and PostgreSQL status updates (lastSeenAt <= cutoff)
 * re-verify staleness so a concurrent fresh ping is never wiped out.
 */
@Component
@ConditionalOnProperty(name = "app.location.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class RiderOfflineCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(RiderOfflineCleanupScheduler.class);

    private final RiderLocationStore locationStore;
    private final RiderRepository riderRepository;
    private final Clock clock;

    public RiderOfflineCleanupScheduler(
            RiderLocationStore locationStore,
            RiderRepository riderRepository,
            Clock clock
    ) {
        this.locationStore = locationStore;
        this.riderRepository = riderRepository;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${app.location.cleanup-interval-ms:15000}")
    @Transactional
    public int evictOfflineRiders() {
        Instant cutoff = clock.instant().minusSeconds(locationStore.getOfflineThresholdSeconds());
        List<UUID> evicted = locationStore.evictOfflineRiders(cutoff.toEpochMilli());
        if (evicted.isEmpty()) {
            return 0;
        }
        int markedOffline = riderRepository.markOfflineIfStaleByIds(evicted, cutoff);
        log.debug("Evicted {} stale rider(s) from Redis; marked {} OFFLINE in PostgreSQL",
                evicted.size(), markedOffline);
        return markedOffline;
    }
}
