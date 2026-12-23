package com.tomato.tomato_backend.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class WebhookSignatureVerifierTest {

    private static final String SECRET = "whsec_aiopen_r2_test";
    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    private AppProperties props(String secret, long toleranceSeconds) {
        return new AppProperties(
                new AppProperties.Jwt("test-jwt-secret-key-at-least-32-bytes-long", 3600, "tomato-live"),
                new AppProperties.Payment(secret, toleranceSeconds),
                new AppProperties.Eval(true),
                new AppProperties.Dispatch(30, 5, List.of(3000, 5000), 10),
                new AppProperties.Location(60, 15000, 6.94, 1.3),
                new AppProperties.Tracking(1800000, 15000),
                new AppProperties.Support("none", "", "", "")
        );
    }

    @Test
    void validSignaturePassesAndReturnsTimestamp() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                props(SECRET, 300), Clock.fixed(NOW, ZoneOffset.UTC));
        byte[] body = "{\n  \"id\": \"evt_1\",\n  \"type\": \"payment.succeeded\"\n}".getBytes(StandardCharsets.UTF_8);
        String header = verifier.computeHeader(NOW.getEpochSecond(), body);

        Instant verified = verifier.verifyAndExtractTimestamp(header, body);
        assertThat(verified).isEqualTo(NOW);
    }

    @Test
    void missingOrBlankSignatureRejected() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                props(SECRET, 300), Clock.fixed(NOW, ZoneOffset.UTC));
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp(null, body))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_WEBHOOK_SIGNATURE);
        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp("   ", body))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_WEBHOOK_SIGNATURE);
    }

    @Test
    void tamperedBodyWhitespaceOrWrongSecretRejected() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                props(SECRET, 300), Clock.fixed(NOW, ZoneOffset.UTC));
        WebhookSignatureVerifier other = new WebhookSignatureVerifier(
                props("whsec_wrong_secret", 300), Clock.fixed(NOW, ZoneOffset.UTC));

        byte[] original = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);
        byte[] extraSpace = "{ \"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);

        String validHeader = verifier.computeHeader(NOW.getEpochSecond(), original);
        String wrongSecretHeader = other.computeHeader(NOW.getEpochSecond(), original);

        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp(validHeader, extraSpace))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_WEBHOOK_SIGNATURE);
        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp(wrongSecretHeader, original))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_WEBHOOK_SIGNATURE);
    }

    @Test
    void malformedHeadersRejected() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                props(SECRET, 300), Clock.fixed(NOW, ZoneOffset.UTC));
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        long t = NOW.getEpochSecond();

        for (String bad : List.of(
                "invalid-header",
                "t=" + t,
                "v1=" + "a".repeat(64),
                "t=notanumber,v1=" + "a".repeat(64),
                "t=" + t + ",v1=not-hex",
                "t=" + t + ",v1=abcd",
                "t=" + t + ",t=" + t + ",v1=" + "a".repeat(64),
                "t=" + t + ",v1=" + "a".repeat(64) + ",extra=1"
        )) {
            assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp(bad, body))
                    .as("Header should be rejected: %s", bad)
                    .isInstanceOf(ApiException.class)
                    .extracting("code").isEqualTo(ErrorCode.INVALID_WEBHOOK_SIGNATURE);
        }
    }

    @Test
    void expiredOrFarFutureTimestampRejected() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                props(SECRET, 300), Clock.fixed(NOW, ZoneOffset.UTC));
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        String staleHeader = verifier.computeHeader(NOW.minusSeconds(301).getEpochSecond(), body);
        String futureHeader = verifier.computeHeader(NOW.plusSeconds(301).getEpochSecond(), body);

        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp(staleHeader, body))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_WEBHOOK_SIGNATURE);
        assertThatThrownBy(() -> verifier.verifyAndExtractTimestamp(futureHeader, body))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ErrorCode.INVALID_WEBHOOK_SIGNATURE);
    }

    @Test
    void blankSecretOrInvalidToleranceFailsFast() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        assertThatThrownBy(() -> new WebhookSignatureVerifier(props("", 300), clock))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new WebhookSignatureVerifier(props(SECRET, 0), clock))
                .isInstanceOf(IllegalStateException.class);
    }
}
