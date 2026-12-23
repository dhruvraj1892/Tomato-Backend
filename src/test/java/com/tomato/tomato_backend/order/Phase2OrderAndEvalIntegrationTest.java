package com.tomato.tomato_backend.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.dto.CreateOrderRequest;
import com.tomato.tomato_backend.order.dto.OrderResponse;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.OutboxStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OrderStatusHistoryRepository;
import com.tomato.tomato_backend.order.repository.OutboxEventRepository;
import com.tomato.tomato_backend.order.service.OrderService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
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
class Phase2OrderAndEvalIntegrationTest {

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
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderStatusHistoryRepository historyRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    private JsonNode provisionActors(int riders, int restaurants, int customers, int capacity) throws Exception {
        String body = """
                {
                  "riders": %d,
                  "restaurants": %d,
                  "customers": %d,
                  "near": {"lat": 12.9716, "lng": 77.5946},
                  "rider_capacity": %d
                }
                """.formatted(riders, restaurants, customers, capacity);

        MvcResult result = mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders.length()").value(riders))
                .andExpect(jsonPath("$.restaurants.length()").value(restaurants))
                .andExpect(jsonPath("$.customers.length()").value(customers))
                .andReturn();

        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    @Test
    void evalActorsContractAndOrderLifecycle() throws Exception {
        JsonNode actors = provisionActors(1, 2, 2, 3);
        String riderToken = actors.get("riders").get(0).get("token").asString();
        int riderCapacity = actors.get("riders").get(0).get("capacity").asInt();
        assertThat(riderCapacity).isEqualTo(3);

        String rest1Id = actors.get("restaurants").get(0).get("id").asString();
        String rest1Token = actors.get("restaurants").get(0).get("token").asString();
        String rest2Token = actors.get("restaurants").get(1).get("token").asString();
        String cust1Id = actors.get("customers").get(0).get("id").asString();
        String cust1Token = actors.get("customers").get(0).get("token").asString();
        String cust2Token = actors.get("customers").get(1).get("token").asString();

        String createBody = """
                {
                  "restaurant_id": "%s",
                  "total": 24.5,
                  "delivery_lat": 12.9750,
                  "delivery_lng": 77.5990
                }
                """.formatted(rest1Id);

        // Missing Idempotency-Key -> 400
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + cust1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"));

        // Non-customer cannot create order -> 403
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + riderToken)
                        .header("Idempotency-Key", "rider-attempt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // Customer cannot spoof another customer_id -> 403
        String spoofBody = """
                {
                  "restaurant_id": "%s",
                  "customer_id": "%s",
                  "total": 24.50,
                  "delivery_lat": 12.9750,
                  "delivery_lng": 77.5990
                }
                """.formatted(rest1Id, actors.get("customers").get(1).get("id").asString());
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + cust1Token)
                        .header("Idempotency-Key", "spoof-attempt")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(spoofBody))
                .andExpect(status().isForbidden());

        // Create order -> 201 with id, status, total (normalized 2 decimals)
        String idemKey = "idem-" + UUID.randomUUID();
        MvcResult created = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + cust1Token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(24.50))
                .andExpect(jsonPath("$.customer_id").value(cust1Id))
                .andExpect(jsonPath("$.restaurant_id").value(rest1Id))
                .andReturn();
        String orderId = jsonMapper.readTree(created.getResponse().getContentAsString()).get("id").asString();
        UUID orderUuid = UUID.fromString(orderId);

        // Sequential idempotent replay returns same order id
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + cust1Token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(orderId));

        // Same key with different payload -> 409 IDEMPOTENCY_CONFLICT
        String differentBody = """
                {
                  "restaurant_id": "%s",
                  "total": 99.00,
                  "delivery_lat": 12.9750,
                  "delivery_lng": 77.5990
                }
                """.formatted(rest1Id);
        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + cust1Token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));

        // GET ownership rules
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + cust1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId));
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + rest1Token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + cust2Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + rest2Token))
                .andExpect(status().isForbidden());

        // Cannot accept order before payment
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + rest1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));

        // Cannot jump PLACED -> READY
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + rest1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));

        // Simulate verified payment succeeding (webhook lands in Phase 3)
        Order order = orderRepository.findById(orderUuid).orElseThrow();
        order.markPaymentSucceeded(Instant.now());
        orderRepository.saveAndFlush(order);

        // Unauthorized restaurant cannot mark READY
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + rest2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isForbidden());

        // Owning restaurant marks READY -> writes ORDER_READY outbox event (async dispatch boundary)
        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + rest1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\",\"reason\":\"Food packed\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.ready_at").isNotEmpty());

        assertThat(outboxEventRepository.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING))
                .anyMatch(e -> e.getAggregateId().equals(orderUuid) && "ORDER_READY".equals(e.getEventType()));

        assertThat(historyRepository.findByOrderIdOrderByCreatedAtAsc(orderUuid))
                .extracting("toStatus")
                .containsExactly(OrderStatus.PLACED, OrderStatus.READY);
    }

    @Test
    void concurrentDuplicateCreateRequestsProduceExactlyOneOrder() throws Exception {
        JsonNode actors = provisionActors(0, 1, 1, 2);
        UUID restId = UUID.fromString(actors.get("restaurants").get(0).get("id").asString());
        UUID custId = UUID.fromString(actors.get("customers").get(0).get("id").asString());
        AuthPrincipal principal = new AuthPrincipal(custId, "cust@eval.tomato.local", Role.CUSTOMER);

        String sharedKey = "race-" + UUID.randomUUID();
        CreateOrderRequest req = new CreateOrderRequest(
                restId, null, new BigDecimal("42.75"), 12.9716, 77.5946);

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        Set<UUID> returnedOrderIds = ConcurrentHashMap.newKeySet();

        long ordersBefore = orderRepository.count();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<OrderResponse>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<OrderResponse> task = () -> {
                    ready.countDown();
                    start.await();
                    return orderService.createOrder(principal, sharedKey, req);
                };
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();

            for (Future<OrderResponse> future : futures) {
                returnedOrderIds.add(future.get().id());
            }
        }

        assertThat(returnedOrderIds).hasSize(1);
        assertThat(orderRepository.count() - ordersBefore).isEqualTo(1);
    }
}
