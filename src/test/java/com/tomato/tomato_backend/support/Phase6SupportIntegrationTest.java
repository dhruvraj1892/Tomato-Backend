package com.tomato.tomato_backend.support;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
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
class Phase6SupportIntegrationTest {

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

    @Autowired private MockMvc mockMvc;
    @Autowired private JsonMapper jsonMapper;
    @Autowired private OrderRepository orderRepository;
    @MockitoBean private SupportLlmClient llmClient;

    @Test
    void supportChatAndDelayClassificationEnforceOwnershipAndUseGroundedBackendData() throws Exception {
        String actorsBody = """
                {
                  "riders": 1,
                  "restaurants": 1,
                  "customers": 2,
                  "near": {"lat": 12.9716, "lng": 77.5946},
                  "rider_capacity": 2
                }
                """;
        MvcResult actorsResult = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(actorsBody))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode actors = jsonMapper.readTree(actorsResult.getResponse().getContentAsString());

        String restId = actors.get("restaurants").get(0).get("id").asString();
        String restToken = actors.get("restaurants").get(0).get("token").asString();
        String riderToken = actors.get("riders").get(0).get("token").asString();
        String cust1Token = actors.get("customers").get(0).get("token").asString();
        String cust2Token = actors.get("customers").get(1).get("token").asString();

        MvcResult created = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + cust1Token)
                        .header("Idempotency-Key", "support-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "restaurant_id": "%s",
                                  "total": 19.99,
                                  "delivery_lat": 12.9800,
                                  "delivery_lng": 77.6000
                                }
                                """.formatted(restId)))
                .andExpect(status().isCreated())
                .andReturn();
        String orderId = jsonMapper.readTree(created.getResponse().getContentAsString()).get("id").asString();

        when(llmClient.classifyIntent(eq("Where is my order?"), any(SupportToolResult.class)))
                .thenReturn(Optional.of(SupportIntent.ORDER_LOCATION));

        // Owner customer gets grounded LLM-intent answer
        mockMvc.perform(post("/api/support/chat")
                        .header("Authorization", "Bearer " + cust1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id":"%s","question":"Where is my order?"}
                                """.formatted(orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId))
                .andExpect(jsonPath("$.intent").value("ORDER_LOCATION"))
                .andExpect(jsonPath("$.answer_source").value("LLM_INTENT_WITH_GROUNDED_FACTS"))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("PLACED")))
                .andExpect(jsonPath("$.delay_classification.classification").value("NO_DELAY"));

        // Delay classification endpoint accessible by owner
        mockMvc.perform(get("/api/support/orders/" + orderId + "/delay-classification")
                        .header("Authorization", "Bearer " + cust1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId))
                .andExpect(jsonPath("$.classification").value("NO_DELAY"));

        // Other customer, rider, and restaurant are forbidden
        for (String forbiddenToken : new String[]{cust2Token, riderToken, restToken}) {
            mockMvc.perform(post("/api/support/chat")
                            .header("Authorization", "Bearer " + forbiddenToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"order_id":"%s","question":"Where is my order?"}
                                    """.formatted(orderId)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mockMvc.perform(get("/api/support/orders/" + orderId + "/delay-classification")
                            .header("Authorization", "Bearer " + forbiddenToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }

        // Provider failure falls back deterministically using real order state
        Order order = orderRepository.findById(UUID.fromString(orderId)).orElseThrow();
        order.markPaymentSucceeded(Instant.now());
        orderRepository.saveAndFlush(order);

        when(llmClient.classifyIntent(eq("What is my current delivery status?"), any(SupportToolResult.class)))
                .thenThrow(new RuntimeException("provider timeout"));

        mockMvc.perform(post("/api/support/chat")
                        .header("Authorization", "Bearer " + cust1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id":"%s","question":"What is my current delivery status?"}
                                """.formatted(orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intent").value("ORDER_STATUS"))
                .andExpect(jsonPath("$.answer_source").value("GROUNDED_FALLBACK"))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("ACCEPTED")))
                .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("SUCCEEDED")));
    }
}
