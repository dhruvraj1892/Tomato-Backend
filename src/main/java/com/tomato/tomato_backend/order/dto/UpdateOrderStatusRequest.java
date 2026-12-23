package com.tomato.tomato_backend.order.dto;

import com.tomato.tomato_backend.order.entity.OrderStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateOrderStatusRequest(
        @NotNull(message = "status is required")
        OrderStatus status,

        @Size(max = 255, message = "reason must be at most 255 characters")
        String reason
) {}
