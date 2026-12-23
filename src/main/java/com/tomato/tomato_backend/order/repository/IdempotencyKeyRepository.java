package com.tomato.tomato_backend.order.repository;

import com.tomato.tomato_backend.order.entity.IdempotencyKey;
import com.tomato.tomato_backend.order.entity.IdempotencyKeyId;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, IdempotencyKeyId> {

    /**
     * Atomic insert-if-absent. Prevents JPA merge() from silently overwriting a concurrent
     * winner's row under READ COMMITTED. Blocks until any conflicting in-flight transaction
     * commits or rolls back, returning 1 for the unique winner and 0 for duplicates.
     */
    @Modifying
    @Query(value = """
            INSERT INTO idempotency_keys (
                actor_id, endpoint, idempotency_key,
                request_hash, resource_id, response_status, response_body,
                created_at, expires_at
            ) VALUES (
                :actorId, :endpoint, :idempotencyKey,
                :requestHash, :resourceId, :responseStatus, CAST(:responseBody AS jsonb),
                :createdAt, :expiresAt
            )
            ON CONFLICT (actor_id, endpoint, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(
            @Param("actorId") UUID actorId,
            @Param("endpoint") String endpoint,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestHash") String requestHash,
            @Param("resourceId") UUID resourceId,
            @Param("responseStatus") int responseStatus,
            @Param("responseBody") String responseBody,
            @Param("createdAt") Instant createdAt,
            @Param("expiresAt") Instant expiresAt
    );
}
