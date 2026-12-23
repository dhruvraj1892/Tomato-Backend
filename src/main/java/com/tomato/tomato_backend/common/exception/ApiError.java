package com.tomato.tomato_backend.common.exception;

import java.time.Instant;
import java.util.Map;

public record ApiError(
        Instant timestamp,
        int status,
        String error,
        ErrorCode code,
        String message,
        String path,
        Map<String, String> details
) {
    public static ApiError of(int status, String error, ErrorCode code, String message, String path) {
        return new ApiError(Instant.now(), status, error, code, message, path, Map.of());
    }

    public static ApiError of(
            int status,
            String error,
            ErrorCode code,
            String message,
            String path,
            Map<String, String> details
    ) {
        return new ApiError(Instant.now(), status, error, code, message, path, details == null ? Map.of() : details);
    }
}
