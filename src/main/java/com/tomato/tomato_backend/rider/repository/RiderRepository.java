package com.tomato.tomato_backend.rider.repository;

import com.tomato.tomato_backend.rider.entity.Rider;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RiderRepository extends JpaRepository<Rider, UUID> {

    Optional<Rider> findByUserId(UUID userId);

    @Query("SELECT r FROM Rider r JOIN FETCH r.user WHERE r.id = :id")
    Optional<Rider> findWithUserById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Rider r WHERE r.id = :id")
    Optional<Rider> findByIdForUpdate(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE Rider r SET r.status = 'OFFLINE' WHERE r.id IN :ids AND r.status = 'ONLINE'")
    int markOfflineByIds(@Param("ids") Collection<UUID> ids);

    @Modifying
    @Query("UPDATE Rider r SET r.status = 'OFFLINE' "
            + "WHERE r.id IN :ids AND r.status = 'ONLINE' AND r.lastSeenAt <= :cutoff")
    int markOfflineIfStaleByIds(@Param("ids") Collection<UUID> ids, @Param("cutoff") Instant cutoff);
}
