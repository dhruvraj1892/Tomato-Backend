package com.tomato.tomato_backend.rider.entity;

import com.tomato.tomato_backend.auth.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "riders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Rider {

    @Id
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(name = "max_capacity", nullable = false)
    private int maxCapacity;

    @Column(name = "active_order_count", nullable = false)
    private int activeOrderCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RiderStatus status;

    @Column(name = "last_lat")
    private Double lastLat;

    @Column(name = "last_lng")
    private Double lastLng;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public Rider(UUID id, User user, int maxCapacity, Instant createdAt) {
        this.id = id;
        this.user = user;
        this.maxCapacity = maxCapacity;
        this.activeOrderCount = 0;
        this.status = RiderStatus.OFFLINE;
        this.createdAt = createdAt;
    }

    public boolean hasAvailableCapacity() {
        return activeOrderCount < maxCapacity;
    }

    public void incrementActiveOrders() {
        if (activeOrderCount >= maxCapacity) {
            throw new IllegalStateException("Rider capacity exceeded for rider " + id);
        }
        this.activeOrderCount++;
    }

    public void decrementActiveOrders() {
        if (this.activeOrderCount > 0) {
            this.activeOrderCount--;
        }
    }

    public void updateLocation(double lat, double lng, Instant seenAt) {
        this.lastLat = lat;
        this.lastLng = lng;
        this.lastSeenAt = seenAt;
        this.status = RiderStatus.ONLINE;
    }

    public void markOffline() {
        this.status = RiderStatus.OFFLINE;
    }
}
