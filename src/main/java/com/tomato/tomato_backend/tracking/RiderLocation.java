package com.tomato.tomato_backend.tracking;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/** The latest committed rider coordinate used in a tracking event. */
public record RiderLocation(
        double lat,
        double lng,
        @JsonProperty("recorded_at") Instant recordedAt
) {}
