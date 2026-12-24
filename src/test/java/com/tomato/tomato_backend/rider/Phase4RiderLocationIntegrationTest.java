package com.tomato.tomato_backend.rider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.rider.dto.UpdateLocationRequest;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.entity.RiderStatus;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import com.tomato.tomato_backend.rider.service.RiderLocationService;
import com.tomato.tomato_backend.rider.service.RiderLocationStore;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class Phase4RiderLocationIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(
            DockerImageName.parse("postgres:16-alpine"));

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>(
            DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    @Container
    @ServiceConnection
    static RabbitMQContainer rabbitmq = new RabbitMQContainer(
            DockerImageName.parse("rabbitmq:3.13-alpine"));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private RiderLocationService riderLocationService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private RiderLocationStore riderLocationStore;

    private record RiderActor(UUID id, String token) {}

    private RiderActor[] createRiders(int count) throws Exception {
        String request = """
                {
                  "riders": %d,
                  "restaurants": 0,
                  "customers": 0,
                  "near": {"lat": 12.9716, "lng": 77.5946},
                  "rider_capacity": 2
                }
                """.formatted(count);

        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode riders = jsonMapper.readTree(result.getResponse().getContentAsString()).get("riders");

        RiderActor[] actors = new RiderActor[count];
        for (int i = 0; i < count; i++) {
            actors[i] = new RiderActor(
                    UUID.fromString(riders.get(i).get("id").asString()),
                    riders.get(i).get("token").asString());
        }
        return actors;
    }

    @Test
    void authenticatedRiderUpdatesOwnRedisAndDurableLocation() throws Exception {
        RiderActor rider = createRiders(1)[0];
        double lat = 12.9750;
        double lng = 77.5990;

        MvcResult result = mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", "Bearer " + rider.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":%.4f,\"lng\":%.4f}".formatted(lat, lng)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rider_id").value(rider.id().toString()))
                .andExpect(jsonPath("$.lat").value(lat))
                .andExpect(jsonPath("$.lng").value(lng))
                .andExpect(jsonPath("$.status").value("ONLINE"))
                .andExpect(jsonPath("$.recorded_at").isNotEmpty())
                .andReturn();

        JsonNode body = jsonMapper.readTree(result.getResponse().getContentAsString());
        Instant recordedAt = Instant.parse(body.get("recorded_at").asString());

        Rider persisted = riderRepository.findById(rider.id()).orElseThrow();
        assertThat(persisted.getStatus()).isEqualTo(RiderStatus.ONLINE);
        assertThat(persisted.getLastLat()).isEqualTo(lat);
        assertThat(persisted.getLastLng()).isEqualTo(lng);
        assertThat(persisted.getLastSeenAt().toEpochMilli()).isEqualTo(recordedAt.toEpochMilli());
        assertThat(persisted.getVersion()).isGreaterThan(0L);

        ArgumentCaptor<Instant> recordedAtCaptor = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Long> versionCaptor = ArgumentCaptor.forClass(Long.class);
        verify(riderLocationStore).recordLocation(
                eq(rider.id()),
                eq(lat),
                eq(lng),
                recordedAtCaptor.capture(),
                versionCaptor.capture());
        assertThat(recordedAtCaptor.getValue()).isEqualTo(recordedAt);
        assertThat(versionCaptor.getValue()).isEqualTo(persisted.getVersion());
    }

    @Test
    void redisIsNotUpdatedWhenPostgreSqlTransactionRollsBack() throws Exception {
        RiderActor actor = createRiders(1)[0];
        Rider rider = riderRepository.findWithUserById(actor.id()).orElseThrow();
        AuthPrincipal principal = new AuthPrincipal(
                rider.getUser().getId(),
                rider.getUser().getEmail(),
                Role.RIDER);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            riderLocationService.updateLocation(
                    principal,
                    actor.id(),
                    new UpdateLocationRequest(12.9750, 77.5990));
            throw new IllegalStateException("forced rollback");
        })).isInstanceOf(IllegalStateException.class)
                .hasMessage("forced rollback");

        verify(riderLocationStore, never()).recordLocation(any(), anyDouble(), anyDouble(), any(), anyLong());
        Rider persisted = riderRepository.findById(actor.id()).orElseThrow();
        assertThat(persisted.getLastLat()).isNull();
        assertThat(persisted.getLastLng()).isNull();
        assertThat(persisted.getStatus()).isEqualTo(RiderStatus.OFFLINE);
    }

    @Test
    void postgresCommitSucceedsWhenPostCommitRedisWriteFails() throws Exception {
        RiderActor rider = createRiders(1)[0];
        doThrow(new RuntimeException("redis unavailable"))
                .when(riderLocationStore)
                .recordLocation(any(), anyDouble(), anyDouble(), any(), anyLong());

        mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", "Bearer " + rider.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9750,\"lng\":77.5990}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ONLINE"));

        Rider persisted = riderRepository.findById(rider.id()).orElseThrow();
        assertThat(persisted.getStatus()).isEqualTo(RiderStatus.ONLINE);
        assertThat(persisted.getLastLat()).isEqualTo(12.9750);
        assertThat(persisted.getLastLng()).isEqualTo(77.5990);
        verify(riderLocationStore).recordLocation(eq(rider.id()), eq(12.9750), eq(77.5990), any(), anyLong());
    }

    @Test
    void unauthenticatedLocationUpdateIsRejected() throws Exception {
        mockMvc.perform(post("/api/riders/" + UUID.randomUUID() + "/location")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9750,\"lng\":77.5990}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void riderCannotUpdateAnotherRidersLocation() throws Exception {
        RiderActor[] riders = createRiders(2);

        mockMvc.perform(post("/api/riders/" + riders[1].id() + "/location")
                        .header("Authorization", "Bearer " + riders[0].token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9750,\"lng\":77.5990}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        verifyNoInteractions(riderLocationStore);
    }

    @Test
    void invalidLatitudeIsRejected() throws Exception {
        RiderActor rider = createRiders(1)[0];

        mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", "Bearer " + rider.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":90.1,\"lng\":77.5990}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.lat").exists());
    }

    @Test
    void invalidLongitudeIsRejected() throws Exception {
        RiderActor rider = createRiders(1)[0];

        mockMvc.perform(post("/api/riders/" + rider.id() + "/location")
                        .header("Authorization", "Bearer " + rider.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.9750,\"lng\":180.1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.lng").exists());
    }
}
