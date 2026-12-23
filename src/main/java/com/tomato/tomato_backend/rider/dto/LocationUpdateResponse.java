package com.tomato.tomato_backend.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_backend.rider.entity.RiderStatus;
import java.time.Instant;
import java.util.UUID;

public record LocationUpdateResponse(
        @JsonProperty("rider_id") UUID riderId,
        double lat,
        double lng,
        RiderStatus status,
        @JsonProperty("recorded_at") Instant recordedAt
) {}
