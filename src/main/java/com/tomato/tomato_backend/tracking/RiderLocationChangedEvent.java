package com.tomato.tomato_backend.tracking;

import java.time.Instant;
import java.util.UUID;

/** Emitted after a rider's PostgreSQL location transaction has committed. */
public record RiderLocationChangedEvent(
        UUID riderId,
        double lat,
        double lng,
        Instant recordedAt
) {}
