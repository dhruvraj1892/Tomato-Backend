package com.tomato.tomato_backend.restaurant.repository;

import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RestaurantRepository extends JpaRepository<Restaurant, UUID> {
    Optional<Restaurant> findByOwnerUserId(UUID ownerUserId);
}
