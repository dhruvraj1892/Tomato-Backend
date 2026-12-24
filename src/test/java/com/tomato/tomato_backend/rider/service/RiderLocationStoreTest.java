package com.tomato.tomato_backend.rider.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

import com.tomato.tomato_backend.common.config.AppProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

@ExtendWith(MockitoExtension.class)
class RiderLocationStoreTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Test
    void locationWriteUpdatesRedisGeoLastSeenHeartbeatMetadataAndVersionKey() {
        Instant now = Instant.parse("2026-12-23T12:00:00Z");
        RiderLocationStore store = new RiderLocationStore(
                redisTemplate,
                properties(),
                Clock.fixed(now, ZoneOffset.UTC));
        UUID riderId = UUID.randomUUID();

        doReturn(1L).when(redisTemplate).execute(any(DefaultRedisScript.class), anyList(), any(Object[].class));

        boolean accepted = store.recordLocation(riderId, 12.9750, 77.5990, now, 4L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<DefaultRedisScript<Long>> scriptCaptor = ArgumentCaptor.forClass(DefaultRedisScript.class);
        ArgumentCaptor<Object[]> argumentsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(redisTemplate).execute(
                scriptCaptor.capture(),
                org.mockito.ArgumentMatchers.eq(List.of(
                        RiderLocationStore.GEO_KEY,
                        RiderLocationStore.LAST_SEEN_KEY,
                        RiderLocationStore.HEARTBEAT_KEY_PREFIX + riderId,
                        RiderLocationStore.META_KEY_PREFIX + riderId,
                        RiderLocationStore.VERSION_KEY_PREFIX + riderId)),
                argumentsCaptor.capture());

        assertThat(accepted).isTrue();
        String script = scriptCaptor.getValue().getScriptAsString();
        assertThat(script).contains("GEOADD", "ZADD", "'SET'", "HSET", "versionKey");
        assertThat(script).contains("incomingVersion <= currentVersion");
        assertThat(argumentsCaptor.getValue()).containsExactly(
                riderId.toString(),
                "77.599",
                "12.975",
                Long.toString(now.toEpochMilli()),
                "60",
                "120",
                "4");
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
