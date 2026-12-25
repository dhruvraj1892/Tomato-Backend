package com.tomato.tomato_backend.rider.service;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.tomato.tomato_backend.common.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Real Redis Lua tests for the location version guard. Skipped when Docker is unavailable.
 * Distinct from {@link RiderLocationStoreTest}, which only asserts the script payload via Mockito.
 */
@Testcontainers(disabledWithoutDocker = true)
class RiderLocationStoreRedisTest {

    @Container
    static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private StringRedisTemplate redisTemplate;
    private RiderLocationStore store;
    private Instant now;

    @BeforeEach
    void setUp() {
        now = Instant.parse("2026-12-23T12:00:00Z");
        LettuceConnectionFactory factory = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
        factory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate(factory);
        redisTemplate.afterPropertiesSet();
        redisTemplate.getConnectionFactory().getConnection().serverCommands().flushAll();
        store = new RiderLocationStore(redisTemplate, properties(), Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void newerVersionIsAcceptedAndRefreshesHeartbeatAndMetadata() {
        UUID riderId = UUID.randomUUID();

        assertThat(store.recordLocation(riderId, 12.9750, 77.5990, now, 1L)).isTrue();

        Point position = store.getLastLocation(riderId).orElseThrow();
        assertThat(position.getY()).isCloseTo(12.9750, within(0.0001));
        assertThat(position.getX()).isCloseTo(77.5990, within(0.0001));
        assertThat(store.getLastSeenAt(riderId)).contains(now);
        assertThat(store.isOnline(riderId)).isTrue();
        assertThat(ttlSeconds(RiderLocationStore.HEARTBEAT_KEY_PREFIX + riderId)).isBetween(1L, 60L);
        assertThat(ttlSeconds(RiderLocationStore.META_KEY_PREFIX + riderId)).isBetween(1L, 120L);
        assertThat(redisTemplate.opsForValue().get(RiderLocationStore.VERSION_KEY_PREFIX + riderId)).isEqualTo("1");
        assertThat(redisTemplate.getExpire(RiderLocationStore.VERSION_KEY_PREFIX + riderId, TimeUnit.SECONDS))
                .isEqualTo(-1L);
    }

    @Test
    void olderOrEqualVersionsAreRejectedAtomically() {
        UUID riderId = UUID.randomUUID();
        Instant later = now.plusSeconds(5);

        assertThat(store.recordLocation(riderId, 12.9750, 77.5990, now, 3L)).isTrue();
        assertThat(store.recordLocation(riderId, 12.9800, 77.6000, later, 3L)).isFalse();
        assertThat(store.recordLocation(riderId, 12.9810, 77.6010, later, 2L)).isFalse();

        Point position = store.getLastLocation(riderId).orElseThrow();
        assertThat(position.getY()).isCloseTo(12.9750, within(0.0001));
        assertThat(position.getX()).isCloseTo(77.5990, within(0.0001));
        assertThat(store.getLastSeenAt(riderId)).contains(now);
        assertThat(redisTemplate.opsForHash().get(RiderLocationStore.META_KEY_PREFIX + riderId, "lat"))
                .isEqualTo("12.975");
        assertThat(redisTemplate.opsForValue().get(RiderLocationStore.VERSION_KEY_PREFIX + riderId)).isEqualTo("3");
    }

    @Test
    void versionProtectionSurvivesMetadataExpiry() {
        UUID riderId = UUID.randomUUID();
        Instant later = now.plusSeconds(8);

        assertThat(store.recordLocation(riderId, 12.9750, 77.5990, now, 5L)).isTrue();
        redisTemplate.delete(RiderLocationStore.META_KEY_PREFIX + riderId);
        assertThat(redisTemplate.hasKey(RiderLocationStore.META_KEY_PREFIX + riderId)).isFalse();
        assertThat(redisTemplate.hasKey(RiderLocationStore.VERSION_KEY_PREFIX + riderId)).isTrue();

        assertThat(store.recordLocation(riderId, 12.9900, 77.6100, later, 4L)).isFalse();
        Point stale = store.getLastLocation(riderId).orElseThrow();
        assertThat(stale.getY()).isCloseTo(12.9750, within(0.0001));

        assertThat(store.recordLocation(riderId, 12.9910, 77.6110, later, 6L)).isTrue();
        Point updated = store.getLastLocation(riderId).orElseThrow();
        assertThat(updated.getY()).isCloseTo(12.9910, within(0.0001));
        assertThat(redisTemplate.hasKey(RiderLocationStore.META_KEY_PREFIX + riderId)).isTrue();
        assertThat(ttlSeconds(RiderLocationStore.META_KEY_PREFIX + riderId)).isBetween(1L, 120L);
    }

    @Test
    void evictionRemovesPresenceButKeepsVersionKey() {
        UUID riderId = UUID.randomUUID();
        assertThat(store.recordLocation(riderId, 12.9750, 77.5990, now, 7L)).isTrue();

        redisTemplate.opsForZSet().add(
                RiderLocationStore.LAST_SEEN_KEY,
                riderId.toString(),
                now.minusSeconds(61).toEpochMilli());

        assertThat(store.evictOfflineRiders()).containsExactly(riderId);
        assertThat(store.getLastLocation(riderId)).isEmpty();
        assertThat(redisTemplate.hasKey(RiderLocationStore.HEARTBEAT_KEY_PREFIX + riderId)).isFalse();
        assertThat(redisTemplate.hasKey(RiderLocationStore.META_KEY_PREFIX + riderId)).isFalse();
        assertThat(redisTemplate.opsForValue().get(RiderLocationStore.VERSION_KEY_PREFIX + riderId)).isEqualTo("7");

        Instant delayed = now.plusSeconds(1);
        assertThat(store.recordLocation(riderId, 12.9700, 77.5900, delayed, 7L)).isFalse();
        assertThat(store.getLastLocation(riderId)).isEmpty();
    }

    @Test
    void evictionDoesNotDeleteRiderThatRefreshedLocationBeforeAtomicCheck() {
        UUID riderId = UUID.randomUUID();
        long staleCutoffMs = now.minusSeconds(60).toEpochMilli();
        assertThat(store.recordLocation(riderId, 12.9750, 77.5990, now, 1L)).isTrue();

        // Simulate a concurrent fresh ping arriving between rangeByScore and atomic eviction.
        assertThat(store.recordLocation(riderId, 12.9800, 77.6050, now.plusSeconds(5), 2L)).isTrue();

        assertThat(store.evictIfStale(riderId, staleCutoffMs)).isFalse();
        Point position = store.getLastLocation(riderId).orElseThrow();
        assertThat(position.getY()).isCloseTo(12.9800, within(0.0001));
        assertThat(position.getX()).isCloseTo(77.6050, within(0.0001));
        assertThat(store.isOnline(riderId)).isTrue();
        assertThat(redisTemplate.hasKey(RiderLocationStore.HEARTBEAT_KEY_PREFIX + riderId)).isTrue();
        assertThat(redisTemplate.hasKey(RiderLocationStore.META_KEY_PREFIX + riderId)).isTrue();
    }

    private long ttlSeconds(String key) {
        Long ttl = redisTemplate.getExpire(key, TimeUnit.SECONDS);
        assertThat(ttl).isNotNull();
        return ttl;
    }

    private AppProperties properties() {
        return new AppProperties(
                new AppProperties.Jwt("test-jwt-secret-key-at-least-32-bytes-long", 3600, "tomato-live"),
                new AppProperties.Payment("whsec_test", 300),
                new AppProperties.Eval(true),
                new AppProperties.Dispatch(30, 5, List.of(3000, 5000), 10),
                new AppProperties.Location(60, 15000, 6.94, 1.3),
                new AppProperties.Tracking(1800000, 15000),
                new AppProperties.Support("none", "", "", ""));
    }
}
