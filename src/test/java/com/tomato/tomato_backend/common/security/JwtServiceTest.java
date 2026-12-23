package com.tomato.tomato_backend.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomato.tomato_backend.common.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static final String TEST_SECRET = "super-secret-test-key-that-is-over-32-bytes!";

    private AppProperties props(String secret, long expirationSeconds, String issuer) {
        return new AppProperties(
                new AppProperties.Jwt(secret, expirationSeconds, issuer),
                new AppProperties.Payment("whsec_test", 300),
                new AppProperties.Eval(true),
                new AppProperties.Dispatch(30, 5, List.of(3000, 5000), 10),
                new AppProperties.Location(60, 15000, 6.94, 1.3),
                new AppProperties.Tracking(1800000, 15000),
                new AppProperties.Support("none", "", "", "")
        );
    }

    @Test
    void generateAndValidateRoundTrip() {
        Instant now = Instant.parse("2026-12-23T12:00:00Z");
        JwtService jwtService = new JwtService(props(TEST_SECRET, 3600, "tomato-live"), Clock.fixed(now, ZoneOffset.UTC));
        UUID userId = UUID.randomUUID();

        String token = jwtService.generateToken(userId, "rider@tomato.test", Role.RIDER);
        AuthPrincipal principal = jwtService.parseAndValidate(token);

        assertThat(principal.userId()).isEqualTo(userId);
        assertThat(principal.email()).isEqualTo("rider@tomato.test");
        assertThat(principal.role()).isEqualTo(Role.RIDER);
    }

    @Test
    void expiredTokenIsRejected() {
        Instant issuedAt = Instant.parse("2026-12-23T12:00:00Z");
        JwtService issuer = new JwtService(props(TEST_SECRET, 60, "tomato-live"), Clock.fixed(issuedAt, ZoneOffset.UTC));
        JwtService verifier = new JwtService(props(TEST_SECRET, 60, "tomato-live"), Clock.fixed(issuedAt.plusSeconds(120), ZoneOffset.UTC));

        String token = issuer.generateToken(UUID.randomUUID(), "cust@tomato.test", Role.CUSTOMER);

        assertThatThrownBy(() -> verifier.parseAndValidate(token))
                .isInstanceOf(JwtService.InvalidJwtException.class);
    }

    @Test
    void wrongSignatureAndWrongIssuerAreRejected() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC);
        JwtService issuer = new JwtService(props(TEST_SECRET, 3600, "tomato-live"), clock);
        JwtService differentSecret = new JwtService(props("another-completely-different-secret-key-32b!", 3600, "tomato-live"), clock);
        JwtService differentIssuer = new JwtService(props(TEST_SECRET, 3600, "other-issuer"), clock);

        String token = issuer.generateToken(UUID.randomUUID(), "admin@tomato.test", Role.ADMIN);

        assertThatThrownBy(() -> differentSecret.parseAndValidate(token))
                .isInstanceOf(JwtService.InvalidJwtException.class);
        assertThatThrownBy(() -> differentIssuer.parseAndValidate(token))
                .isInstanceOf(JwtService.InvalidJwtException.class);
    }

    @Test
    void blankOrShortSecretFailsFast() {
        Clock clock = Clock.systemUTC();
        assertThatThrownBy(() -> new JwtService(props("", 3600, "tomato-live"), clock))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new JwtService(props("too-short", 3600, "tomato-live"), clock))
                .isInstanceOf(IllegalStateException.class);
    }
}
