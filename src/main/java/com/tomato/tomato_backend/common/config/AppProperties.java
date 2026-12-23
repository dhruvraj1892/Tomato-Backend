package com.tomato.tomato_backend.common.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Payment payment,
        Eval eval,
        Dispatch dispatch,
        Location location,
        Tracking tracking,
        Support support
) {

    public record Jwt(
            String secret,
            long expirationSeconds,
            String issuer
    ) {}

    public record Payment(
            String webhookSecret,
            long webhookToleranceSeconds
    ) {}

    public record Eval(
            boolean enabled
    ) {}

    public record Dispatch(
            int offerTimeoutSeconds,
            int retryDelaySeconds,
            List<Integer> radiiMeters,
            int maxRetries
    ) {}

    public record Location(
            int offlineThresholdSeconds,
            long cleanupIntervalMs,
            double citySpeedMps,
            double roadFactor
    ) {}

    public record Tracking(
            long emitterTimeoutMs,
            long heartbeatIntervalMs
    ) {}

    public record Support(
            String provider,
            String apiKey,
            String baseUrl,
            String model
    ) {}
}
