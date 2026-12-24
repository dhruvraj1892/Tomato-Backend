package com.tomato.tomato_backend.dispatch.repository;

import com.tomato.tomato_backend.dispatch.entity.DispatchOffer;
import com.tomato.tomato_backend.dispatch.entity.DispatchOfferStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DispatchOfferRepository extends JpaRepository<DispatchOffer, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM DispatchOffer o WHERE o.id = :id")
    Optional<DispatchOffer> findByIdForUpdate(@Param("id") UUID id);

    Optional<DispatchOffer> findByOrderIdAndStatus(UUID orderId, DispatchOfferStatus status);

    List<DispatchOffer> findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtAsc(
            UUID riderId, DispatchOfferStatus status, Instant now);

    @Query("SELECT o.riderId FROM DispatchOffer o WHERE o.orderId = :orderId")
    List<UUID> findOfferedRiderIds(@Param("orderId") UUID orderId);

    long countByOrderId(UUID orderId);

    List<DispatchOffer> findByStatusAndExpiresAtLessThanEqual(DispatchOfferStatus status, Instant now);

    boolean existsByOrderIdAndRiderId(UUID orderId, UUID riderId);
}
