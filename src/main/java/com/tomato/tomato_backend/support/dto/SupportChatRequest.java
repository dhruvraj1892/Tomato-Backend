package com.tomato.tomato_backend.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record SupportChatRequest(
        @NotNull @JsonProperty("order_id") UUID orderId,
        @NotBlank @Size(max = 1_000) String question
) {}
