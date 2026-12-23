package com.tomato.tomato_backend.rider.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;

class RiderLocationStoreDistanceTest {

    @Test
    void preservesMetersAtTheApplicationBoundaryWhileUsingKilometersForRedis() {
        Distance redisRadius = RiderLocationStore.redisRadius(2_500.0);

        assertThat(redisRadius.getMetric()).isEqualTo(Metrics.KILOMETERS);
        assertThat(redisRadius.getValue()).isEqualTo(2.5);
        assertThat(RiderLocationStore.redisDistanceInMeters(redisRadius)).isEqualTo(2_500.0);
    }
}
