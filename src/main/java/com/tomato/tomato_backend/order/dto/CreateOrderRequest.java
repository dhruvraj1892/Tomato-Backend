package com.tomato.tomato_backend.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.UUID;

public record CreateOrderRequest(
        @JsonProperty("restaurant_id")
        @NotNull(message = "restaurant_id is required")
        UUID restaurantId,

        @JsonProperty("customer_id")
        UUID customerId,

        @NotNull(message = "total is required")
        @DecimalMin(value = "0.00", message = "total must be non-negative")
        @Digits(integer = 10, fraction = 2, message = "total must have at most 2 decimal places")
        BigDecimal total,

        @JsonProperty("delivery_lat")
        @NotNull(message = "delivery_lat is required")
        @DecimalMin(value = "-90.0", message = "delivery_lat must be between -90 and 90")
        @DecimalMax(value = "90.0", message = "delivery_lat must be between -90 and 90")
        Double deliveryLat,

        @JsonProperty("delivery_lng")
        @NotNull(message = "delivery_lng is required")
        @DecimalMin(value = "-180.0", message = "delivery_lng must be between -180 and 180")
        @DecimalMax(value = "180.0", message = "delivery_lng must be between -180 and 180")
        Double deliveryLng
) {}
