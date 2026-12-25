package com.tomato.tomato_backend.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.auth.repository.UserRepository;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.security.JwtService;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.dispatch.entity.DispatchOffer;
import com.tomato.tomato_backend.dispatch.entity.DispatchOfferStatus;
import com.tomato.tomato_backend.dispatch.repository.DispatchOfferRepository;
import com.tomato.tomato_backend.dispatch.service.DispatchOfferExpiryProcessor;
import com.tomato.tomato_backend.dispatch.service.DispatchService;
import com.tomato.tomato_backend.dispatch.service.OrderReadyOutboxProcessor;
import com.tomato.tomato_backend.dispatch.service.RiderOfferService;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.OutboxEvent;
import com.tomato.tomato_backend.order.entity.OutboxStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OutboxEventRepository;
import com.tomato.tomato_backend.order.service.OrderService;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.restaurant.repository.RestaurantRepository;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import com.tomato.tomato_backend.rider.service.RiderLocationStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "app.dispatch.enabled=true")
@Testcontainers(disabledWithoutDocker = true)
class Phase4DispatchIntegrationTest {

    @Container @ServiceConnection static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"));
    @Container @ServiceConnection(name = "redis") static GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);
    @Container @ServiceConnection static RabbitMQContainer rabbitmq = new RabbitMQContainer(DockerImageName.parse("rabbitmq:3.13-alpine"));

    @Autowired MockMvc mockMvc;
    @Autowired UserRepository users;
    @Autowired RestaurantRepository restaurants;
    @Autowired RiderRepository riders;
    @Autowired OrderRepository orders;
    @Autowired OutboxEventRepository outboxEvents;
    @Autowired DispatchOfferRepository offers;
    @Autowired DispatchService dispatchService;
    @Autowired DispatchOfferExpiryProcessor expiryProcessor;
    @Autowired OrderReadyOutboxProcessor orderReadyOutboxProcessor;
    @Autowired RiderOfferService riderOfferService;
    @Autowired RiderLocationStore locations;
    @Autowired JwtService jwt;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redisTemplate;

    @BeforeEach
    void resetState() {
        jdbc.execute("TRUNCATE TABLE dispatch_offers, outbox_events, orders, riders, restaurants, users CASCADE");
        redisTemplate.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
    }

    @Test
    void offersAreRiderScopedAndAValidRiderCanAccept() throws Exception {
        Fixture fixture = fixture(2, 2);
        dispatchService.dispatchOrder(fixture.orders[0].getId());
        DispatchOffer offer = offers.findByOrderIdAndStatus(fixture.orders[0].getId(), DispatchOfferStatus.PENDING).orElseThrow();
        Rider owner = fixture.riders[0].getId().equals(offer.getRiderId()) ? fixture.riders[0] : fixture.riders[1];
        Rider other = owner.getId().equals(fixture.riders[0].getId()) ? fixture.riders[1] : fixture.riders[0];

        mockMvc.perform(get("/api/riders/" + owner.getId() + "/offers").header("Authorization", bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.offers[0].offer_id").value(offer.getId().toString()));
        mockMvc.perform(get("/api/riders/" + other.getId() + "/offers").header("Authorization", bearer(other)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.offers").isEmpty());

        mockMvc.perform(post("/api/riders/" + owner.getId() + "/offers/" + offer.getId() + "/accept")
                        .header("Authorization", bearer(owner)))
                .andExpect(status().isNoContent());

        assertThat(offers.findById(offer.getId()).orElseThrow().getStatus()).isEqualTo(DispatchOfferStatus.ACCEPTED);
        assertThat(orders.findWithDetailsById(fixture.orders[0].getId()).orElseThrow().getRider().getId()).isEqualTo(owner.getId());
        assertThat(riders.findById(owner.getId()).orElseThrow().getActiveOrderCount()).isEqualTo(1);
    }

    @Test
    void expiredOfferIsRejectedAndRetriedWithNextRider() throws Exception {
        Fixture fixture = fixture(2, 1);
        DispatchOffer expired = offers.save(new DispatchOffer(UUID.randomUUID(), fixture.orders[0].getId(), fixture.riders[0].getId(),
                1, 10, Instant.now().minusSeconds(31), Instant.now().minusSeconds(1)));

        mockMvc.perform(post("/api/riders/" + fixture.riders[0].getId() + "/offers/" + expired.getId() + "/accept")
                        .header("Authorization", bearer(fixture.riders[0])))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_EXPIRED"));

        assertThat(offers.findById(expired.getId()).orElseThrow().getStatus()).isEqualTo(DispatchOfferStatus.EXPIRED);
        DispatchOffer retry = offers.findByOrderIdAndStatus(fixture.orders[0].getId(), DispatchOfferStatus.PENDING).orElseThrow();
        assertThat(retry.getRiderId()).isEqualTo(fixture.riders[1].getId());
    }

    @Test
    void expiredOfferIsRetriedByExpiryProcessor() {
        Fixture fixture = fixture(2, 2);
        DispatchOffer expired = offers.saveAndFlush(new DispatchOffer(UUID.randomUUID(), fixture.orders[0].getId(),
                fixture.riders[0].getId(), 1, 10, Instant.now().minusSeconds(31), Instant.now().minusSeconds(1)));

        expiryProcessor.expireAndRetry(expired.getId());

        assertThat(offers.findById(expired.getId()).orElseThrow().getStatus()).isEqualTo(DispatchOfferStatus.EXPIRED);
        DispatchOffer retry = offers.findByOrderIdAndStatus(fixture.orders[0].getId(), DispatchOfferStatus.PENDING).orElseThrow();
        assertThat(retry.getRiderId()).isEqualTo(fixture.riders[1].getId());
        assertThat(retry.getAttemptNumber()).isEqualTo(2);
        assertThat(outboxEvents.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).isEmpty();
    }

    @Test
    void noEligibleRiderKeepsTheReadyEventPendingUntilARiderAppears() {
        Fixture fixture = fixture(0, 1);
        UUID orderId = fixture.orders[0].getId();
        OutboxEvent event = readyEvent(orderId, Instant.now());

        orderReadyOutboxProcessor.process(event.getId());

        assertThat(offers.countByOrderId(orderId)).isZero();
        assertThat(outboxEvents.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(outboxEvents.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).hasSize(1);

        Rider rider = addOnlineRider(12.9716, 77.5946);
        orderReadyOutboxProcessor.publishPendingOrderReadyEvents();

        DispatchOffer offer = offers.findByOrderIdAndStatus(orderId, DispatchOfferStatus.PENDING).orElseThrow();
        assertThat(offer.getRiderId()).isEqualTo(rider.getId());
        assertThat(outboxEvents.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(offers.countByOrderId(orderId)).isEqualTo(1);
    }

    @Test
    void duplicateReadyEventsDoNotCreateDuplicateOffersWhileWaitingForARider() {
        Fixture fixture = fixture(0, 1);
        UUID orderId = fixture.orders[0].getId();
        OutboxEvent first = readyEvent(orderId, Instant.now());
        OutboxEvent second = readyEvent(orderId, Instant.now().plusMillis(1));

        orderReadyOutboxProcessor.process(first.getId());
        orderReadyOutboxProcessor.process(second.getId());

        assertThat(offers.countByOrderId(orderId)).isZero();
        assertThat(outboxEvents.findById(first.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(outboxEvents.findById(second.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PENDING);

        Rider rider = addOnlineRider(12.9716, 77.5946);
        orderReadyOutboxProcessor.publishPendingOrderReadyEvents();

        assertThat(offers.countByOrderId(orderId)).isEqualTo(1);
        assertThat(offers.findByOrderIdAndStatus(orderId, DispatchOfferStatus.PENDING).orElseThrow().getRiderId())
                .isEqualTo(rider.getId());
        assertThat(outboxEvents.findById(first.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(outboxEvents.findById(second.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
    }

    @Test
    void cancelledOrderIsPublishedOnceAndNotRetried() {
        Fixture fixture = fixture(1, 1);
        UUID orderId = fixture.orders[0].getId();
        Order order = orders.findById(orderId).orElseThrow();
        order.applyTransition(OrderStatus.CANCELLED, Instant.now());
        orders.saveAndFlush(order);
        OutboxEvent event = readyEvent(orderId, Instant.now());

        orderReadyOutboxProcessor.process(event.getId());
        orderReadyOutboxProcessor.publishPendingOrderReadyEvents();

        assertThat(outboxEvents.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(outboxEvents.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).isEmpty();
        assertThat(offers.countByOrderId(orderId)).isZero();
    }

    @Test
    void alreadyAssignedOrderIsNotRetried() {
        Fixture fixture = fixture(1, 1);
        UUID orderId = fixture.orders[0].getId();
        jdbc.update("UPDATE orders SET rider_id = ? WHERE id = ?", fixture.riders[0].getId(), orderId);
        OutboxEvent event = readyEvent(orderId, Instant.now());

        orderReadyOutboxProcessor.process(event.getId());
        orderReadyOutboxProcessor.publishPendingOrderReadyEvents();

        assertThat(outboxEvents.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(outboxEvents.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).isEmpty();
        assertThat(offers.countByOrderId(orderId)).isZero();
    }

    @Test
    void expiredOfferWithNoSuccessorIsRetriedWhenAnotherRiderComesOnline() throws Exception {
        Fixture fixture = fixture(1, 1);
        UUID orderId = fixture.orders[0].getId();
        DispatchOffer expired = offers.saveAndFlush(new DispatchOffer(UUID.randomUUID(), orderId, fixture.riders[0].getId(),
                1, 10, Instant.now().minusSeconds(31), Instant.now().minusSeconds(1)));

        expiryProcessor.expireAndRetry(expired.getId());

        assertThat(offers.findById(expired.getId()).orElseThrow().getStatus()).isEqualTo(DispatchOfferStatus.EXPIRED);
        assertThat(offers.findByOrderIdAndStatus(orderId, DispatchOfferStatus.PENDING)).isEmpty();
        assertThat(outboxEvents.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).hasSize(1);

        mockMvc.perform(post("/api/riders/" + fixture.riders[0].getId() + "/offers/" + expired.getId() + "/accept")
                        .header("Authorization", bearer(fixture.riders[0])))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OFFER_NOT_AVAILABLE"));
        assertThat(outboxEvents.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).hasSize(1);

        Rider replacement = addOnlineRider(12.9720, 77.5950);
        orderReadyOutboxProcessor.publishPendingOrderReadyEvents();

        DispatchOffer retry = offers.findByOrderIdAndStatus(orderId, DispatchOfferStatus.PENDING).orElseThrow();
        assertThat(retry.getRiderId()).isEqualTo(replacement.getId());
        assertThat(offers.countByOrderId(orderId)).isEqualTo(2);
        assertThat(outboxEvents.findTop100ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING)).isEmpty();
    }

    @Test
    void twoRidersRacingToAcceptTheSameOfferLeaveOnePersistedAssignment() throws Exception {
        Fixture fixture = fixture(2, 2);
        dispatchService.dispatchOrder(fixture.orders[0].getId());
        DispatchOffer offer = offers.findByOrderIdAndStatus(fixture.orders[0].getId(), DispatchOfferStatus.PENDING).orElseThrow();
        Rider owner = riderById(fixture, offer.getRiderId());
        Rider other = otherRider(fixture, owner);

        List<ErrorCodeResult> results = concurrently(
                () -> accept(owner, offer.getId()),
                () -> accept(other, offer.getId()));

        assertThat(results).extracting(ErrorCodeResult::accepted).containsExactlyInAnyOrder(true, false);
        assertThat(results).filteredOn(result -> !result.accepted()).extracting(ErrorCodeResult::code)
                .containsExactly("FORBIDDEN");
        assertThat(offers.findById(offer.getId()).orElseThrow().getStatus()).isEqualTo(DispatchOfferStatus.ACCEPTED);
        Order persisted = orders.findWithDetailsById(fixture.orders[0].getId()).orElseThrow();
        assertThat(persisted.getRider().getId()).isEqualTo(owner.getId());
        assertThat(riders.findById(owner.getId()).orElseThrow().getActiveOrderCount()).isEqualTo(1);
        assertThat(riders.findById(other.getId()).orElseThrow().getActiveOrderCount()).isZero();
    }

    @Test
    void capacityTwoRiderCannotPersistMoreThanTwoConcurrentAssignments() throws Exception {
        Fixture fixture = fixture(1, 2, 3);
        Rider rider = fixture.riders[0];
        for (Order order : fixture.orders) {
            dispatchService.dispatchOrder(order.getId());
        }
        List<UUID> offerIds = new ArrayList<>();
        for (Order order : fixture.orders) {
            offerIds.add(offers.findByOrderIdAndStatus(order.getId(), DispatchOfferStatus.PENDING).orElseThrow().getId());
        }

        List<ErrorCodeResult> results = concurrently(
                () -> accept(rider, offerIds.get(0)),
                () -> accept(rider, offerIds.get(1)),
                () -> accept(rider, offerIds.get(2)));

        assertThat(results).filteredOn(ErrorCodeResult::accepted).hasSize(2);
        assertThat(results).filteredOn(result -> !result.accepted()).extracting(ErrorCodeResult::code)
                .containsExactly("RIDER_CAPACITY_EXCEEDED");
        assertThat(riders.findById(rider.getId()).orElseThrow().getActiveOrderCount()).isEqualTo(2);
        assertThat(fixture.orders).allSatisfy(order -> {
            Order persisted = orders.findWithDetailsById(order.getId()).orElseThrow();
            if (persisted.getRider() != null) {
                assertThat(persisted.getRider().getId()).isEqualTo(rider.getId());
            }
        });
        assertThat(List.of(fixture.orders)).filteredOn(order ->
                orders.findWithDetailsById(order.getId()).orElseThrow().getRider() != null).hasSize(2);
        assertThat(offers.findAll()).filteredOn(offer -> offerIds.contains(offer.getId()))
                .extracting(DispatchOffer::getStatus)
                .containsExactlyInAnyOrder(DispatchOfferStatus.ACCEPTED, DispatchOfferStatus.ACCEPTED, DispatchOfferStatus.PENDING);
    }

    @Test
    void duplicateReadyOutboxEventsCreateOnlyOnePendingOffer() {
        Fixture fixture = fixture(2, 2);
        OutboxEvent first = outboxEvents.save(new OutboxEvent(UUID.randomUUID(), "ORDER", fixture.orders[0].getId(),
                OrderService.OUTBOX_EVENT_ORDER_READY, "{}", Instant.now()));
        OutboxEvent second = outboxEvents.save(new OutboxEvent(UUID.randomUUID(), "ORDER", fixture.orders[0].getId(),
                OrderService.OUTBOX_EVENT_ORDER_READY, "{}", Instant.now().plusMillis(1)));

        orderReadyOutboxProcessor.process(first.getId());
        orderReadyOutboxProcessor.process(second.getId());

        assertThat(offers.countByOrderId(fixture.orders[0].getId())).isEqualTo(1);
        assertThat(offers.findByOrderIdAndStatus(fixture.orders[0].getId(), DispatchOfferStatus.PENDING)).isPresent();
        assertThat(outboxEvents.findById(first.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(outboxEvents.findById(second.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
    }

    private OutboxEvent readyEvent(UUID orderId, Instant createdAt) {
        return outboxEvents.save(new OutboxEvent(
                UUID.randomUUID(), "ORDER", orderId, OrderService.OUTBOX_EVENT_ORDER_READY, "{}", createdAt));
    }

    private Rider addOnlineRider(double lat, double lng) {
        Instant now = Instant.now();
        User user = users.save(new User(UUID.randomUUID(), UUID.randomUUID() + "@rider.test", "h", Role.RIDER, now));
        Rider rider = new Rider(UUID.randomUUID(), user, 2, now);
        rider.updateLocation(lat, lng, now);
        rider = riders.save(rider);
        locations.recordLocation(rider.getId(), lat, lng, now, 1);
        return rider;
    }

    private Fixture fixture(int riderCount, int capacity) {
        return fixture(riderCount, capacity, 1);
    }

    private Fixture fixture(int riderCount, int capacity, int orderCount) {
        Instant now = Instant.now();
        User customer = users.save(new User(UUID.randomUUID(), UUID.randomUUID() + "@customer.test", "h", Role.CUSTOMER, now));
        User owner = users.save(new User(UUID.randomUUID(), UUID.randomUUID() + "@restaurant.test", "h", Role.RESTAURANT, now));
        Restaurant restaurant = restaurants.save(new Restaurant(UUID.randomUUID(), owner, "Dispatch Test", 12.9716, 77.5946, 15, true, now));
        Rider[] riderList = new Rider[riderCount];
        for (int i = 0; i < riderCount; i++) {
            User user = users.save(new User(UUID.randomUUID(), UUID.randomUUID() + "@rider.test", "h", Role.RIDER, now));
            Rider rider = new Rider(UUID.randomUUID(), user, capacity, now);
            rider.updateLocation(12.9716 + (i * .001), 77.5946 + (i * .001), now);
            rider = riders.save(rider);
            locations.recordLocation(rider.getId(), rider.getLastLat(), rider.getLastLng(), now, 1);
            riderList[i] = rider;
        }
        Order[] orderList = new Order[orderCount];
        for (int i = 0; i < orderCount; i++) {
            Order order = new Order(UUID.randomUUID(), customer, restaurant, new BigDecimal("10.00"), 12.98, 77.60, now);
            order.markPaymentSucceeded(now);
            order.applyTransition(OrderStatus.READY, now);
            orderList[i] = orders.save(order);
        }
        return new Fixture(riderList, orderList);
    }

    private String bearer(Rider rider) {
        Rider persisted = riders.findWithUserById(rider.getId()).orElseThrow();
        return "Bearer " + jwt.generateToken(
                persisted.getUser().getId(), persisted.getUser().getEmail(), Role.RIDER);
    }

    private ErrorCodeResult accept(Rider rider, UUID offerId) {
        try {
            Rider persisted = riders.findWithUserById(rider.getId()).orElseThrow();
            riderOfferService.acceptOffer(new AuthPrincipal(
                    persisted.getUser().getId(), persisted.getUser().getEmail(), Role.RIDER), persisted.getId(), offerId);
            return new ErrorCodeResult(true, null);
        } catch (ApiException exception) {
            return new ErrorCodeResult(false, exception.getCode().name());
        }
    }

    @SafeVarargs
    private final List<ErrorCodeResult> concurrently(Callable<ErrorCodeResult>... calls) throws Exception {
        CountDownLatch ready = new CountDownLatch(calls.length);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(calls.length)) {
            List<Future<ErrorCodeResult>> futures = new ArrayList<>();
            for (Callable<ErrorCodeResult> call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return call.call();
                }));
            }
            assertThat(ready.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<ErrorCodeResult> results = new ArrayList<>();
            for (Future<ErrorCodeResult> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    private Rider riderById(Fixture fixture, UUID riderId) {
        return List.of(fixture.riders).stream().filter(rider -> rider.getId().equals(riderId)).findFirst().orElseThrow();
    }

    private Rider otherRider(Fixture fixture, Rider rider) {
        return List.of(fixture.riders).stream().filter(candidate -> !candidate.getId().equals(rider.getId())).findFirst().orElseThrow();
    }

    private record Fixture(Rider[] riders, Order[] orders) {}

    private record ErrorCodeResult(boolean accepted, String code) {}
}
