package com.tomato.tomato_backend.common.security;

import com.tomato.tomato_backend.common.config.AppProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Service
public class JwtService {

    private static final int MIN_SECRET_BYTES = 32;
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_EMAIL = "email";

    private final SecretKey signingKey;
    private final long expirationSeconds;
    private final String issuer;
    private final Clock clock;

    public JwtService(AppProperties properties, Clock clock) {
        AppProperties.Jwt jwt = properties.jwt();
        if (jwt == null || !StringUtils.hasText(jwt.secret())) {
            throw new IllegalStateException("JWT_SECRET environment variable (app.jwt.secret) must be configured.");
        }
        byte[] keyBytes = jwt.secret().getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("app.jwt.secret must be at least " + MIN_SECRET_BYTES + " bytes for HS256.");
        }
        if (jwt.expirationSeconds() <= 0) {
            throw new IllegalStateException("app.jwt.expiration-seconds must be positive.");
        }
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
        this.expirationSeconds = jwt.expirationSeconds();
        this.issuer = StringUtils.hasText(jwt.issuer()) ? jwt.issuer() : "tomato-live";
        this.clock = clock;
    }

    public String generateToken(UUID userId, String email, Role role) {
        Instant now = clock.instant();
        Instant expiry = now.plusSeconds(expirationSeconds);
        return Jwts.builder()
                .issuer(issuer)
                .subject(userId.toString())
                .claim(CLAIM_EMAIL, email)
                .claim(CLAIM_ROLE, role.name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();
    }

    public AuthPrincipal parseAndValidate(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(issuer)
                    .clock(() -> Date.from(clock.instant()))
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            UUID userId = UUID.fromString(claims.getSubject());
            String email = claims.get(CLAIM_EMAIL, String.class);
            String roleName = claims.get(CLAIM_ROLE, String.class);
            Role role = Role.valueOf(roleName);
            return new AuthPrincipal(userId, email, role);
        } catch (JwtException | IllegalArgumentException | NullPointerException ex) {
            throw new InvalidJwtException("Invalid or expired JWT token", ex);
        }
    }

    public static class InvalidJwtException extends RuntimeException {
        public InvalidJwtException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
