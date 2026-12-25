package com.tomato.tomato_backend.rider.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tomato.tomato_backend.rider.repository.RiderRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RiderOfflineCleanupSchedulerTest {

    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");

    @Mock
    private RiderLocationStore locationStore;

    @Mock
    private RiderRepository riderRepository;

    @Test
    void marksOnlyActuallyEvictedStaleRidersOfflineUsingCutoffGuard() {
        RiderOfflineCleanupScheduler scheduler = new RiderOfflineCleanupScheduler(
                locationStore, riderRepository, Clock.fixed(NOW, ZoneOffset.UTC));
        UUID staleRiderId = UUID.randomUUID();
        Instant cutoff = NOW.minusSeconds(60);

        when(locationStore.getOfflineThresholdSeconds()).thenReturn(60);
        when(locationStore.evictOfflineRiders(cutoff.toEpochMilli())).thenReturn(List.of(staleRiderId));
        when(riderRepository.markOfflineIfStaleByIds(List.of(staleRiderId), cutoff)).thenReturn(1);

        int updated = scheduler.evictOfflineRiders();

        assertThat(updated).isEqualTo(1);
        verify(riderRepository).markOfflineIfStaleByIds(List.of(staleRiderId), cutoff);
    }

    @Test
    void skipsDatabaseUpdateWhenNoRidersWereEvicted() {
        RiderOfflineCleanupScheduler scheduler = new RiderOfflineCleanupScheduler(
                locationStore, riderRepository, Clock.fixed(NOW, ZoneOffset.UTC));
        Instant cutoff = NOW.minusSeconds(60);

        when(locationStore.getOfflineThresholdSeconds()).thenReturn(60);
        when(locationStore.evictOfflineRiders(cutoff.toEpochMilli())).thenReturn(List.of());

        int updated = scheduler.evictOfflineRiders();

        assertThat(updated).isZero();
        verifyNoInteractions(riderRepository);
    }
}
