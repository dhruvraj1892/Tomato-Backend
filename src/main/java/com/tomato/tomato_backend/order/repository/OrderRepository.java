package com.tomato.tomato_backend.order.repository;

import com.tomato.tomato_backend.order.entity.Order;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT o FROM Order o JOIN FETCH o.restaurant JOIN FETCH o.customer LEFT JOIN FETCH o.rider WHERE o.id = :id")
    Optional<Order> findWithDetailsById(@Param("id") UUID id);
}
