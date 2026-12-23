package com.tomato.tomato_backend.order.service;

import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import com.tomato.tomato_backend.order.entity.IdempotencyKey;
import com.tomato.tomato_backend.order.entity.IdempotencyKeyId;
import com.tomato.tomato_backend.order.repository.IdempotencyKeyRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdempotencyService {

    private static final Duration KEY_TTL = Duration.ofHours(24);

    private final IdempotencyKeyRepository repository;
    private final Clock clock;

    public IdempotencyService(IdempotencyKeyRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public String computeHash(String canonicalPayload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonicalPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    @Transactional(readOnly = true)
    public Optional<IdempotencyKey> findExisting(UUID actorId, String endpoint, String key) {
        return repository.findById(new IdempotencyKeyId(actorId, endpoint, key));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Optional<IdempotencyKey> findExistingInNewTx(UUID actorId, String endpoint, String key) {
        return repository.findById(new IdempotencyKeyId(actorId, endpoint, key));
    }

    public void assertMatchingHash(IdempotencyKey existing, String requestHash) {
        if (!existing.getRequestHash().equals(requestHash)) {
            throw ApiException.conflict(
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency-Key was already used with a different request payload");
        }
    }

    /**
     * Atomically inserts an idempotency record only if absent.
     *
     * @return true if this transaction won and inserted the record; false if another
     *         transaction already holds the key (caller must roll back its side effects
     *         and replay the winning record).
     */
    public boolean insertIfAbsent(
            UUID actorId,
            String endpoint,
            String key,
            String requestHash,
            UUID resourceId,
            int responseStatus,
            String responseBodyJson
    ) {
        Instant now = clock.instant();
        int inserted = repository.insertIfAbsent(
                actorId,
                endpoint,
                key,
                requestHash,
                resourceId,
                responseStatus,
                responseBodyJson,
                now,
                now.plus(KEY_TTL));
        return inserted == 1;
    }
}
