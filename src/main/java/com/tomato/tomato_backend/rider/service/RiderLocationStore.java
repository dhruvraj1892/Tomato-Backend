package com.tomato.tomato_backend.rider.service;

import com.tomato.tomato_backend.common.config.AppProperties;
import com.tomato.tomato_backend.rider.dto.NearbyRider;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class RiderLocationStore {

    public static final String GEO_KEY = "riders:geo";
    public static final String LAST_SEEN_KEY = "riders:last_seen";
    public static final String HEARTBEAT_KEY_PREFIX = "rider:heartbeat:";
    public static final String META_KEY_PREFIX = "rider:meta:";
    /**
     * Monotonic write token copied from Rider.version. Stored without a TTL so a delayed
     * afterCommit cannot resurrect a rider after metadata (120s) expires or after eviction.
     */
    public static final String VERSION_KEY_PREFIX = "rider:locver:";
    private static final double METERS_PER_KILOMETER = 1_000.0;

    /**
     * Atomically projects a committed PostgreSQL rider location into Redis. The independent
     * version key is compared before GEO, last-seen, heartbeat, or metadata are touched.
     */
    private static final DefaultRedisScript<Long> UPDATE_LOCATION_SCRIPT = new DefaultRedisScript<>(
            """
            local geoKey = KEYS[1]
            local lastSeenKey = KEYS[2]
            local heartbeatKey = KEYS[3]
            local metaKey = KEYS[4]
            local versionKey = KEYS[5]

            local riderId = ARGV[1]
            local lng = ARGV[2]
            local lat = ARGV[3]
            local nowMs = ARGV[4]
            local heartbeatTtl = tonumber(ARGV[5])
            local metaTtl = tonumber(ARGV[6])
            local incomingVersion = tonumber(ARGV[7])

            local stored = redis.call('GET', versionKey)
            local currentVersion = 0
            if stored then
              currentVersion = tonumber(stored) or 0
            end
            if incomingVersion <= currentVersion then
              return 0
            end

            redis.call('GEOADD', geoKey, lng, lat, riderId)
            redis.call('ZADD', lastSeenKey, nowMs, riderId)
            redis.call('SET', heartbeatKey, nowMs, 'EX', heartbeatTtl)
            redis.call('HSET', metaKey, 'lat', lat, 'lng', lng, 'ts', nowMs)
            redis.call('EXPIRE', metaKey, metaTtl)
            redis.call('SET', versionKey, incomingVersion)
            return 1
            """,
            Long.class);

    /**
     * Atomically evicts a rider from Redis presence keys only if last_seen is still at or
     * before cutoffMs. Prevents a concurrent fresh ping from being deleted by cleanup.
     * Leaves the version key untouched so delayed afterCommit writes cannot resurrect the rider.
     */
    private static final DefaultRedisScript<Long> EVICT_IF_STALE_SCRIPT = new DefaultRedisScript<>(
            """
            local geoKey = KEYS[1]
            local lastSeenKey = KEYS[2]
            local heartbeatKey = KEYS[3]
            local metaKey = KEYS[4]

            local riderId = ARGV[1]
            local cutoffMs = tonumber(ARGV[2])

            local score = redis.call('ZSCORE', lastSeenKey, riderId)
            if (not score) or (tonumber(score) > cutoffMs) then
              return 0
            end

            redis.call('ZREM', geoKey, riderId)
            redis.call('ZREM', lastSeenKey, riderId)
            redis.call('DEL', heartbeatKey)
            redis.call('DEL', metaKey)
            return 1
            """,
            Long.class);

    private final StringRedisTemplate redisTemplate;
    private final int offlineThresholdSeconds;
    private final Clock clock;

    public RiderLocationStore(
            StringRedisTemplate redisTemplate,
            AppProperties properties,
            Clock clock
    ) {
        this.redisTemplate = redisTemplate;
        int threshold = properties.location() != null ? properties.location().offlineThresholdSeconds() : 60;
        if (threshold <= 0) {
            throw new IllegalStateException("app.location.offline-threshold-seconds must be positive.");
        }
        this.offlineThresholdSeconds = threshold;
        this.clock = clock;
    }

    public int getOfflineThresholdSeconds() {
        return offlineThresholdSeconds;
    }

    /**
     * @return {@code true} if this version was accepted and Redis presence was updated;
     *         {@code false} if a newer or equal version was already stored.
     */
    public boolean recordLocation(UUID riderId, double lat, double lng, Instant recordedAt, long version) {
        long nowMs = recordedAt.toEpochMilli();
        String id = riderId.toString();
        int metaTtl = offlineThresholdSeconds * 2;

        Long accepted = redisTemplate.execute(
                UPDATE_LOCATION_SCRIPT,
                List.of(
                        GEO_KEY,
                        LAST_SEEN_KEY,
                        HEARTBEAT_KEY_PREFIX + id,
                        META_KEY_PREFIX + id,
                        VERSION_KEY_PREFIX + id),
                id,
                Double.toString(lng),
                Double.toString(lat),
                Long.toString(nowMs),
                Integer.toString(offlineThresholdSeconds),
                Integer.toString(metaTtl),
                Long.toString(version));
        return accepted != null && accepted == 1L;
    }

    public Optional<Point> getLastLocation(UUID riderId) {
        List<Point> points = redisTemplate.opsForGeo().position(GEO_KEY, riderId.toString());
        if (points == null || points.isEmpty() || points.get(0) == null) {
            return Optional.empty();
        }
        return Optional.of(points.get(0));
    }

    public Optional<Instant> getLastSeenAt(UUID riderId) {
        Double score = redisTemplate.opsForZSet().score(LAST_SEEN_KEY, riderId.toString());
        return score != null ? Optional.of(Instant.ofEpochMilli(score.longValue())) : Optional.empty();
    }

    public boolean isOnline(UUID riderId) {
        String id = riderId.toString();
        Double score = redisTemplate.opsForZSet().score(LAST_SEEN_KEY, id);
        if (score == null) {
            return false;
        }
        long nowMs = clock.instant().toEpochMilli();
        long thresholdMs = offlineThresholdSeconds * 1000L;
        if (nowMs - score.longValue() >= thresholdMs) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.hasKey(HEARTBEAT_KEY_PREFIX + id));
    }

    /**
     * Queries nearby riders from Redis GEO sorted by ascending distance, filtering out
     * riders whose heartbeat expired or whose last ping is older than offlineThresholdSeconds.
     */
    public List<NearbyRider> findNearbyOnlineRiders(double lat, double lng, double radiusMeters, int limit) {
        if (radiusMeters <= 0 || limit <= 0) {
            return List.of();
        }

        Circle searchArea = new Circle(new Point(lng, lat), redisRadius(radiusMeters));
        RedisGeoCommands.GeoRadiusCommandArgs args = RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                .includeDistance()
                .includeCoordinates()
                .sortAscending()
                .limit(limit);

        GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                redisTemplate.opsForGeo().radius(GEO_KEY, searchArea, args);

        if (results == null || results.getContent().isEmpty()) {
            return List.of();
        }

        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> candidates = results.getContent();
        List<String> riderIds = candidates.stream()
                .map(r -> r.getContent().getName())
                .toList();

        // Pipeline presence checks (last_seen score + heartbeat existence) in one Redis round-trip.
        List<Object> pipelineResults = redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
            for (String id : riderIds) {
                connection.zScore(LAST_SEEN_KEY.getBytes(StandardCharsets.UTF_8), id.getBytes(StandardCharsets.UTF_8));
                connection.exists((HEARTBEAT_KEY_PREFIX + id).getBytes(StandardCharsets.UTF_8));
            }
            return null;
        });

        long nowMs = clock.instant().toEpochMilli();
        long thresholdMs = offlineThresholdSeconds * 1000L;
        List<NearbyRider> online = new ArrayList<>();

        for (int i = 0; i < candidates.size(); i++) {
            Object scoreObj = pipelineResults.get(i * 2);
            Object existsObj = pipelineResults.get(i * 2 + 1);

            if (!(scoreObj instanceof Double score)) {
                continue;
            }
            boolean heartbeatAlive = existsObj instanceof Boolean b ? b
                    : (existsObj instanceof Long l && l > 0);
            if (!heartbeatAlive || (nowMs - score.longValue() >= thresholdMs)) {
                continue;
            }

            GeoResult<RedisGeoCommands.GeoLocation<String>> entry = candidates.get(i);
            Point point = entry.getContent().getPoint();
            double distanceMeters = entry.getDistance() != null ? redisDistanceInMeters(entry.getDistance()) : 0.0;

            online.add(new NearbyRider(
                    UUID.fromString(riderIds.get(i)),
                    point.getY(),
                    point.getX(),
                    distanceMeters,
                    Instant.ofEpochMilli(score.longValue())));
        }

        return online;
    }

    /**
     * Spring Data Commons 4.2 supports kilometres, miles, and neutral distance metrics,
     * but not metres. Redis receives the radius in kilometres and returns distances in the
     * selected metric; this application retains metres at its public boundary.
     */
    static Distance redisRadius(double meters) {
        return new Distance(meters / METERS_PER_KILOMETER, Metrics.KILOMETERS);
    }

    static double redisDistanceInMeters(Distance redisDistance) {
        return redisDistance.in(Metrics.KILOMETERS).getValue() * METERS_PER_KILOMETER;
    }

    /**
     * Removes riders silent for at least offlineThresholdSeconds from Redis GEO, last_seen,
     * heartbeat, and metadata. Each candidate is re-checked atomically in Lua so a concurrent
     * fresh location update is never deleted. The version key is intentionally left in place so
     * a delayed afterCommit with a stale JPA version cannot re-insert GEO coordinates after eviction.
     *
     * @return UUIDs of riders actually evicted so callers can sync their DB status to OFFLINE.
     */
    public List<UUID> evictOfflineRiders() {
        long cutoffMs = clock.instant().toEpochMilli() - (offlineThresholdSeconds * 1000L);
        return evictOfflineRiders(cutoffMs);
    }

    public List<UUID> evictOfflineRiders(long cutoffMs) {
        Set<String> staleIds = redisTemplate.opsForZSet().rangeByScore(LAST_SEEN_KEY, Double.NEGATIVE_INFINITY, cutoffMs);
        if (staleIds == null || staleIds.isEmpty()) {
            return Collections.emptyList();
        }

        List<UUID> evicted = new ArrayList<>(staleIds.size());
        for (String id : staleIds) {
            UUID riderId = UUID.fromString(id);
            if (evictIfStale(riderId, cutoffMs)) {
                evicted.add(riderId);
            }
        }
        return evicted;
    }

    boolean evictIfStale(UUID riderId, long cutoffMs) {
        String id = riderId.toString();
        Long removed = redisTemplate.execute(
                EVICT_IF_STALE_SCRIPT,
                List.of(
                        GEO_KEY,
                        LAST_SEEN_KEY,
                        HEARTBEAT_KEY_PREFIX + id,
                        META_KEY_PREFIX + id),
                id,
                Long.toString(cutoffMs));
        return removed != null && removed == 1L;
    }
}
