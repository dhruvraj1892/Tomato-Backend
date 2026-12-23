package com.tomato.tomato_backend.restaurant.entity;

import com.tomato.tomato_backend.auth.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "restaurants")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Restaurant {

    @Id
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_user_id", nullable = false, unique = true)
    private User ownerUser;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private double lat;

    @Column(nullable = false)
    private double lng;

    @Column(name = "avg_prep_minutes", nullable = false)
    private int avgPrepMinutes;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public Restaurant(
            UUID id,
            User ownerUser,
            String name,
            double lat,
            double lng,
            int avgPrepMinutes,
            boolean active,
            Instant createdAt
    ) {
        this.id = id;
        this.ownerUser = ownerUser;
        this.name = name;
        this.lat = lat;
        this.lng = lng;
        this.avgPrepMinutes = avgPrepMinutes;
        this.active = active;
        this.createdAt = createdAt;
    }
}
