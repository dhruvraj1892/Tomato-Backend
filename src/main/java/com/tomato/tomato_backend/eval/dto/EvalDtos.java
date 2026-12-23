package com.tomato.tomato_backend.eval.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;

public final class EvalDtos {

    private EvalDtos() {}

    public record GeoPoint(
            @NotNull(message = "lat is required")
            @DecimalMin(value = "-90.0", message = "lat must be between -90 and 90")
            @DecimalMax(value = "90.0", message = "lat must be between -90 and 90")
            Double lat,

            @NotNull(message = "lng is required")
            @DecimalMin(value = "-180.0", message = "lng must be between -180 and 180")
            @DecimalMax(value = "180.0", message = "lng must be between -180 and 180")
            Double lng
    ) {}

    public record CreateActorsRequest(
            @Min(0) @Max(1000) int riders,
            @Min(0) @Max(1000) int restaurants,
            @Min(0) @Max(1000) int customers,
            @NotNull(message = "near is required") @Valid GeoPoint near,
            @JsonProperty("rider_capacity")
            @Min(value = 1, message = "rider_capacity must be at least 1")
            @Max(value = 20, message = "rider_capacity must be at most 20")
            Integer riderCapacity
    ) {}

    public record RiderActor(UUID id, String token, int capacity) {}

    public record RestaurantActor(UUID id, String token) {}

    public record CustomerActor(UUID id, String token) {}

    public record CreateActorsResponse(
            List<RiderActor> riders,
            List<RestaurantActor> restaurants,
            List<CustomerActor> customers
    ) {}
}
