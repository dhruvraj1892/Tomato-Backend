package com.tomato.tomato_backend.payment.service;

import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class WebhookSignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final int EXPECTED_MAC_BYTES = 32;

    private final byte[] secretBytes;
    private final long toleranceSeconds;
    private final Clock clock;

    public WebhookSignatureVerifier(AppProperties properties, Clock clock) {
        AppProperties.Payment payment = properties.payment();
        if (payment == null || !StringUtils.hasText(payment.webhookSecret())) {
            throw new IllegalStateException(
                    "PAYMENT_WEBHOOK_SECRET environment variable (app.payment.webhook-secret) must be configured.");
        }
        if (payment.webhookToleranceSeconds() <= 0) {
            throw new IllegalStateException("app.payment.webhook-tolerance-seconds must be positive.");
        }
        this.secretBytes = payment.webhookSecret().getBytes(StandardCharsets.UTF_8);
        this.toleranceSeconds = payment.webhookToleranceSeconds();
        this.clock = clock;
    }

    /**
     * Verifies X-Signature header format (t=&lt;unix_seconds&gt;,v1=&lt;hex_hmac_sha256&gt;),
     * enforces timestamp replay tolerance, and performs constant-time HMAC-SHA256
     * verification over "&lt;t&gt;.&lt;raw_body_bytes&gt;".
     */
    public Instant verifyAndExtractTimestamp(String signatureHeader, byte[] rawBody) {
        if (!StringUtils.hasText(signatureHeader)) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "Missing X-Signature header");
        }
        if (rawBody == null) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "Missing webhook request body");
        }

        String timestampValue = null;
        String signatureHex = null;

        String[] parts = signatureHeader.split(",");
        for (String rawPart : parts) {
            String part = rawPart.trim();
            int eq = part.indexOf('=');
            if (eq <= 0 || eq == part.length() - 1) {
                throw ApiException.unauthorized(
                        ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                        "Malformed X-Signature header");
            }
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if ("t".equals(key)) {
                if (timestampValue != null) {
                    throw ApiException.unauthorized(
                            ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                            "Duplicate timestamp in X-Signature header");
                }
                timestampValue = value;
            } else if ("v1".equals(key)) {
                if (signatureHex != null) {
                    throw ApiException.unauthorized(
                            ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                            "Duplicate v1 signature in X-Signature header");
                }
                signatureHex = value;
            } else {
                throw ApiException.unauthorized(
                        ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                        "Unexpected parameter in X-Signature header");
            }
        }

        if (timestampValue == null || signatureHex == null) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "X-Signature header must include t and v1 values");
        }

        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestampValue);
        } catch (NumberFormatException ex) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "Invalid timestamp in X-Signature header");
        }

        long nowSeconds = clock.instant().getEpochSecond();
        if (Math.abs(nowSeconds - timestampSeconds) > toleranceSeconds) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "Webhook signature timestamp is outside the allowed tolerance window");
        }

        byte[] providedMac;
        try {
            providedMac = HexFormat.of().parseHex(signatureHex);
        } catch (IllegalArgumentException ex) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "Invalid hex signature in X-Signature header");
        }

        if (providedMac.length != EXPECTED_MAC_BYTES) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "Invalid signature length in X-Signature header");
        }

        byte[] expectedMac = computeMacBytes(timestampSeconds, rawBody);
        if (!MessageDigest.isEqual(expectedMac, providedMac)) {
            throw ApiException.unauthorized(
                    ErrorCode.INVALID_WEBHOOK_SIGNATURE,
                    "Webhook signature verification failed");
        }

        return Instant.ofEpochSecond(timestampSeconds);
    }

    public String computeHeader(long timestampSeconds, byte[] rawBody) {
        String hex = HexFormat.of().formatHex(computeMacBytes(timestampSeconds, rawBody));
        return "t=" + timestampSeconds + ",v1=" + hex;
    }

    private byte[] computeMacBytes(long timestampSeconds, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            mac.update(Long.toString(timestampSeconds).getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            mac.update(rawBody);
            return mac.doFinal();
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }
}
