package com.tomato.tomato_backend.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OrderStatusHistoryRepository;
import com.tomato.tomato_backend.payment.dto.PaymentWebhookResponse;
import com.tomato.tomato_backend.payment.entity.PaymentEvent;
import com.tomato.tomato_backend.payment.entity.PaymentEventStatus;
import com.tomato.tomato_backend.payment.repository.PaymentEventRepository;
import com.tomato.tomato_backend.payment.service.PaymentWebhookService;
import com.tomato.tomato_backend.payment.service.WebhookSignatureVerifier;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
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
class Phase3PaymentWebhookIntegrationTest {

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
    private WebhookSignatureVerifier signatureVerifier;

    @Autowired
    private PaymentWebhookService webhookService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderStatusHistoryRepository historyRepository;

    @Autowired
    private PaymentEventRepository paymentEventRepository;

    @Autowired
    private Clock clock;

    private record TestOrder(UUID orderId, String restaurantToken, String customerToken) {}

    private TestOrder createPlacedOrder(String total) throws Exception {
        String actorsBody = """
                {
                  "riders": 0,
                  "restaurants": 1,
                  "customers": 1,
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
        String custToken = actors.get("customers").get(0).get("token").asString();

        String orderBody = """
                {
                  "restaurant_id": "%s",
                  "total": %s,
                  "delivery_lat": 12.9750,
                  "delivery_lng": 77.5990
                }
                """.formatted(restId, total);
        MvcResult orderResult = mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + custToken)
                        .header("Idempotency-Key", "pay-test-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody))
                .andExpect(status().isCreated())
                .andReturn();
        UUID orderId = UUID.fromString(
                jsonMapper.readTree(orderResult.getResponse().getContentAsString()).get("id").asString());
        return new TestOrder(orderId, restToken, custToken);
    }

    private String webhookBody(String eventId, String type, UUID orderId, String amount) {
        // Deliberately include non-compact formatting to prove raw-body signature verification.
        return """
                {
                  "id": "%s",
                  "type": "%s",
                  "data": {
                    "order_id": "%s",
                    "amount": %s
                  }
                }
                """.formatted(eventId, type, orderId, amount);
    }

    @Test
    void validWebhookAcceptsOrderAndDuplicateIsIdempotent() throws Exception {
        TestOrder testOrder = createPlacedOrder("499.00");
        String eventId = "evt-" + UUID.randomUUID();
        String body = webhookBody(eventId, "payment.succeeded", testOrder.orderId(), "499.00");
        byte[] raw = body.getBytes(StandardCharsets.UTF_8);
        String sig = signatureVerifier.computeHeader(clock.instant().getEpochSecond(), raw);

        // First delivery -> processed, PLACED -> ACCEPTED, payment_status -> SUCCEEDED
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", sig)
                        .content(raw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.received").value(true))
                .andExpect(jsonPath("$.status").value("processed"))
                .andExpect(jsonPath("$.event_id").value(eventId))
                .andExpect(jsonPath("$.order_id").value(testOrder.orderId().toString()));

        Order order = orderRepository.findById(testOrder.orderId()).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(order.getAcceptedAt()).isNotNull();

        PaymentEvent event = paymentEventRepository.findByProviderEventId(eventId).orElseThrow();
        assertThat(event.getStatus()).isEqualTo(PaymentEventStatus.PROCESSED);
        assertThat(event.getAmount()).isEqualByComparingTo("499.00");

        // Duplicate delivery of same event -> 200 duplicate, no extra transition
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", sig)
                        .content(raw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("duplicate"));

        // Different event ID for already-paid order -> 200 ignored, no extra transition
        String secondEventId = "evt-" + UUID.randomUUID();
        byte[] secondRaw = webhookBody(secondEventId, "payment.succeeded", testOrder.orderId(), "499.00")
                .getBytes(StandardCharsets.UTF_8);
        String secondSig = signatureVerifier.computeHeader(clock.instant().getEpochSecond(), secondRaw);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", secondSig)
                        .content(secondRaw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ignored"));

        assertThat(paymentEventRepository.findByProviderEventId(secondEventId).orElseThrow().getStatus())
                .isEqualTo(PaymentEventStatus.IGNORED);
        assertThat(historyRepository.findByOrderIdOrderByCreatedAtAsc(testOrder.orderId()))
                .extracting("toStatus")
                .containsExactly(OrderStatus.PLACED, OrderStatus.ACCEPTED);

        // Restaurant can now mark ACCEPTED -> READY
        mockMvc.perform(post("/api/orders/" + testOrder.orderId() + "/status")
                        .header("Authorization", "Bearer " + testOrder.restaurantToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));
    }

    @Test
    void rejectsMissingInvalidMalformedAndExpiredSignaturesWithoutMutatingOrder() throws Exception {
        TestOrder testOrder = createPlacedOrder("150.00");
        byte[] raw = webhookBody("evt-" + UUID.randomUUID(), "payment.succeeded", testOrder.orderId(), "150.00")
                .getBytes(StandardCharsets.UTF_8);
        long now = clock.instant().getEpochSecond();

        // Missing X-Signature
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(raw))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Invalid signature (wrong v1)
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "t=" + now + ",v1=" + "0".repeat(64))
                        .content(raw))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Malformed signature
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "bad-format")
                        .content(raw))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Expired timestamp (10 minutes ago)
        String expiredSig = signatureVerifier.computeHeader(now - 600, raw);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", expiredSig)
                        .content(raw))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_SIGNATURE"));

        // Unpaid order still cannot be manually moved to ACCEPTED
        mockMvc.perform(post("/api/orders/" + testOrder.orderId() + "/status")
                        .header("Authorization", "Bearer " + testOrder.restaurantToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));

        Order unchanged = orderRepository.findById(testOrder.orderId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(unchanged.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void rejectsAmountMismatchUnknownOrderAndIgnoresNonSucceededEvents() throws Exception {
        TestOrder testOrder = createPlacedOrder("499.00");
        long now = clock.instant().getEpochSecond();

        // Wrong amount (498.99)
        String wrongEvtId = "evt-" + UUID.randomUUID();
        byte[] wrongRaw = webhookBody(wrongEvtId, "payment.succeeded", testOrder.orderId(), "498.99")
                .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signatureVerifier.computeHeader(now, wrongRaw))
                        .content(wrongRaw))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_AMOUNT_MISMATCH"));
        assertThat(paymentEventRepository.findByProviderEventId(wrongEvtId)).isEmpty();

        // Sub-cent precision mismatch (499.001) must NOT silently round to 499.00
        String subCentEvtId = "evt-" + UUID.randomUUID();
        byte[] subCentRaw = webhookBody(subCentEvtId, "payment.succeeded", testOrder.orderId(), "499.001")
                .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signatureVerifier.computeHeader(now, subCentRaw))
                        .content(subCentRaw))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PAYMENT_AMOUNT_MISMATCH"));
        assertThat(paymentEventRepository.findByProviderEventId(subCentEvtId)).isEmpty();

        // Unknown order -> 404
        String unknownEvtId = "evt-" + UUID.randomUUID();
        byte[] unknownRaw = webhookBody(unknownEvtId, "payment.succeeded", UUID.randomUUID(), "499.00")
                .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signatureVerifier.computeHeader(now, unknownRaw))
                        .content(unknownRaw))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        assertThat(paymentEventRepository.findByProviderEventId(unknownEvtId)).isEmpty();

        // Failed payment event -> 200 ignored, order unchanged
        String failedEvtId = "evt-" + UUID.randomUUID();
        byte[] failedRaw = webhookBody(failedEvtId, "payment.failed", testOrder.orderId(), "499.00")
                .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signatureVerifier.computeHeader(now, failedRaw))
                        .content(failedRaw))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ignored"));

        assertThat(paymentEventRepository.findByProviderEventId(failedEvtId).orElseThrow().getStatus())
                .isEqualTo(PaymentEventStatus.IGNORED);
        Order unchanged = orderRepository.findById(testOrder.orderId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(unchanged.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void concurrentDuplicateWebhookDeliveriesProcessExactlyOnce() throws Exception {
        TestOrder testOrder = createPlacedOrder("250.00");
        String eventId = "evt-race-" + UUID.randomUUID();
        byte[] raw = webhookBody(eventId, "payment.succeeded", testOrder.orderId(), "250.00")
                .getBytes(StandardCharsets.UTF_8);
        String sig = signatureVerifier.computeHeader(clock.instant().getEpochSecond(), raw);

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<String> statuses = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<PaymentWebhookResponse>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Callable<PaymentWebhookResponse> task = () -> {
                    ready.countDown();
                    start.await();
                    return webhookService.processWebhook(sig, raw);
                };
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();
            for (Future<PaymentWebhookResponse> future : futures) {
                statuses.add(future.get().status());
            }
        }

        assertThat(statuses.stream().filter("processed"::equals).count()).isEqualTo(1);
        assertThat(statuses.stream().filter("duplicate"::equals).count()).isEqualTo(threads - 1);
        assertThat(historyRepository.findByOrderIdOrderByCreatedAtAsc(testOrder.orderId()))
                .extracting("toStatus")
                .containsExactly(OrderStatus.PLACED, OrderStatus.ACCEPTED);
        assertThat(paymentEventRepository.findByProviderEventId(eventId)).isPresent();
    }

    @Test
    void concurrentDistinctEventsForSameOrderAcceptOnlyOnce() throws Exception {
        TestOrder testOrder = createPlacedOrder("320.00");
        long now = clock.instant().getEpochSecond();

        int threads = 6;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<String> statuses = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<PaymentWebhookResponse>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                byte[] raw = webhookBody("evt-distinct-" + UUID.randomUUID(),
                        "payment.succeeded", testOrder.orderId(), "320.00").getBytes(StandardCharsets.UTF_8);
                String sig = signatureVerifier.computeHeader(now, raw);
                Callable<PaymentWebhookResponse> task = () -> {
                    ready.countDown();
                    start.await();
                    return webhookService.processWebhook(sig, raw);
                };
                futures.add(pool.submit(task));
            }
            ready.await();
            start.countDown();
            for (Future<PaymentWebhookResponse> future : futures) {
                statuses.add(future.get().status());
            }
        }

        assertThat(statuses.stream().filter("processed"::equals).count()).isEqualTo(1);
        assertThat(statuses.stream().filter("ignored"::equals).count()).isEqualTo(threads - 1);
        assertThat(historyRepository.findByOrderIdOrderByCreatedAtAsc(testOrder.orderId()))
                .extracting("toStatus")
                .containsExactly(OrderStatus.PLACED, OrderStatus.ACCEPTED);
    }
}
