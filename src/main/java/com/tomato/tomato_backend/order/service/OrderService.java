package com.tomato.tomato_backend.order.service;

import com.tomato.tomato_backend.auth.entity.User;
import com.tomato.tomato_backend.auth.repository.UserRepository;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.dto.CreateOrderRequest;
import com.tomato.tomato_backend.order.dto.OrderResponse;
import com.tomato.tomato_backend.order.dto.UpdateOrderStatusRequest;
import com.tomato.tomato_backend.order.entity.IdempotencyKey;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.OrderStatusHistory;
import com.tomato.tomato_backend.order.entity.OutboxEvent;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OrderStatusHistoryRepository;
import com.tomato.tomato_backend.order.repository.OutboxEventRepository;
import com.tomato.tomato_backend.restaurant.entity.Restaurant;
import com.tomato.tomato_backend.restaurant.repository.RestaurantRepository;
import com.tomato.tomato_backend.rider.entity.Rider;
import com.tomato.tomato_backend.rider.repository.RiderRepository;
import com.tomato.tomato_backend.tracking.OrderStatusChangedEvent;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

@Service
public class OrderService {

    public static final String CREATE_ORDER_ENDPOINT = "POST /api/orders";
    public static final String OUTBOX_EVENT_ORDER_READY = "ORDER_READY";

    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final UserRepository userRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final OrderStateMachine stateMachine;
    private final IdempotencyService idempotencyService;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final TransactionTemplate txTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public OrderService(
            OrderRepository orderRepository,
            OrderStatusHistoryRepository historyRepository,
            OutboxEventRepository outboxEventRepository,
            UserRepository userRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            OrderStateMachine stateMachine,
            IdempotencyService idempotencyService,
            JsonMapper jsonMapper,
            Clock clock,
            PlatformTransactionManager transactionManager,
            ApplicationEventPublisher eventPublisher
    ) {
        this.orderRepository = orderRepository;
        this.historyRepository = historyRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.userRepository = userRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.stateMachine = stateMachine;
        this.idempotencyService = idempotencyService;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.txTemplate = new TransactionTemplate(transactionManager);
        this.eventPublisher = eventPublisher;
    }

    /**
     * Creates an order idempotently. Concurrent requests with the same Idempotency-Key
     * are serialized by the database primary key; the losing transaction rolls back cleanly
     * and replays the winning response.
     */
    public OrderResponse createOrder(
            AuthPrincipal principal,
            String idempotencyKey,
            CreateOrderRequest request
    ) {
        if (principal.role() != Role.CUSTOMER) {
            throw ApiException.forbidden("Only customers can create orders");
        }
        if (!StringUtils.hasText(idempotencyKey)) {
            throw ApiException.badRequest(ErrorCode.MISSING_HEADER, "Idempotency-Key header must not be blank");
        }
        if (request.customerId() != null && !request.customerId().equals(principal.userId())) {
            throw ApiException.forbidden("Customers can only create orders for themselves");
        }

        String trimmedKey = idempotencyKey.trim();
        BigDecimal normalizedTotal = Order.normalizeMoney(request.total());
        String canonicalPayload = request.restaurantId() + "|" + normalizedTotal.toPlainString()
                + "|" + request.deliveryLat() + "|" + request.deliveryLng();
        String requestHash = idempotencyService.computeHash(canonicalPayload);

        Optional<IdempotencyKey> existing = idempotencyService.findExisting(
                principal.userId(), CREATE_ORDER_ENDPOINT, trimmedKey);
        if (existing.isPresent()) {
            return replayOrThrowConflict(existing.get(), requestHash);
        }

        OrderResponse created = txTemplate.execute(status -> {
            OrderResponse response = createOrderInTx(principal, trimmedKey, requestHash, request, normalizedTotal);
            if (response == null) {
                status.setRollbackOnly();
            }
            return response;
        });

        if (created != null) {
            return created;
        }

        IdempotencyKey winner = idempotencyService
                .findExistingInNewTx(principal.userId(), CREATE_ORDER_ENDPOINT, trimmedKey)
                .orElseThrow(() -> ApiException.conflict(
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Concurrent duplicate request could not resolve winning order"));
        return replayOrThrowConflict(winner, requestHash);
    }

    private OrderResponse createOrderInTx(
            AuthPrincipal principal,
            String idempotencyKey,
            String requestHash,
            CreateOrderRequest request,
            BigDecimal normalizedTotal
    ) {
        User customer = userRepository.findById(principal.userId())
                .orElseThrow(() -> ApiException.notFound("Customer account not found"));

        Restaurant restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> ApiException.notFound("Restaurant not found"));
        if (!restaurant.isActive()) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "Restaurant is not accepting orders");
        }

        Instant now = clock.instant();
        UUID orderId = UUID.randomUUID();
        Order order = new Order(
                orderId,
                customer,
                restaurant,
                normalizedTotal,
                request.deliveryLat(),
                request.deliveryLng(),
                now);
        orderRepository.save(order);

        historyRepository.save(new OrderStatusHistory(
                UUID.randomUUID(),
                orderId,
                null,
                OrderStatus.PLACED,
                principal.userId(),
                principal.role(),
                "Order placed",
                now));

        OrderResponse response = OrderResponse.from(order);
        String bodyJson = jsonMapper.writeValueAsString(response);
        boolean won = idempotencyService.insertIfAbsent(
                principal.userId(),
                CREATE_ORDER_ENDPOINT,
                idempotencyKey,
                requestHash,
                orderId,
                HttpStatus.CREATED.value(),
                bodyJson);

        return won ? response : null;
    }

    private OrderResponse replayOrThrowConflict(IdempotencyKey existing, String requestHash) {
        idempotencyService.assertMatchingHash(existing, requestHash);
        return jsonMapper.readValue(existing.getResponseBody(), OrderResponse.class);
    }

    @Transactional
    public OrderResponse updateStatus(
            AuthPrincipal principal,
            UUID orderId,
            UpdateOrderStatusRequest request
    ) {
        OrderStatus target = request.status();

        // Maintain consistent lock ordering (Rider -> Order) when a transition may release rider capacity.
        Rider lockedRider = null;
        if (target == OrderStatus.DELIVERED || target == OrderStatus.CANCELLED) {
            Order snapshot = orderRepository.findWithDetailsById(orderId)
                    .orElseThrow(() -> ApiException.notFound("Order not found"));
            if (snapshot.getRider() != null) {
                lockedRider = riderRepository.findByIdForUpdate(snapshot.getRider().getId()).orElse(null);
            }
        }

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found"));

        OrderStatus previous = order.getStatus();
        stateMachine.validateApiTransition(order, target, principal.userId(), principal.role());

        Instant now = clock.instant();
        order.applyTransition(target, now);

        historyRepository.save(new OrderStatusHistory(
                UUID.randomUUID(),
                order.getId(),
                previous,
                target,
                principal.userId(),
                principal.role(),
                request.reason(),
                now));

        if (target == OrderStatus.READY) {
            // Async dispatch signal persisted atomically; never dispatch inside HTTP request.
            String payload = jsonMapper.writeValueAsString(Map.of(
                    "order_id", order.getId().toString(),
                    "restaurant_id", order.getRestaurant().getId().toString(),
                    "restaurant_lat", order.getRestaurant().getLat(),
                    "restaurant_lng", order.getRestaurant().getLng(),
                    "ready_at", now.toString()));
            outboxEventRepository.save(new OutboxEvent(
                    UUID.randomUUID(),
                    "ORDER",
                    order.getId(),
                    OUTBOX_EVENT_ORDER_READY,
                    payload,
                    now));
        }

        if ((target == OrderStatus.DELIVERED || target == OrderStatus.CANCELLED) && order.getRider() != null) {
            Rider riderToRelease = (lockedRider != null && lockedRider.getId().equals(order.getRider().getId()))
                    ? lockedRider
                    : riderRepository.findByIdForUpdate(order.getRider().getId()).orElse(null);
            if (riderToRelease != null) {
                riderToRelease.decrementActiveOrders();
            }
        }

        eventPublisher.publishEvent(new OrderStatusChangedEvent(order.getId(), now));

        return OrderResponse.from(order);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(AuthPrincipal principal, UUID orderId) {
        Order order = orderRepository.findWithDetailsById(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found"));

        if (!canViewOrder(principal, order)) {
            throw ApiException.forbidden("You do not have permission to view this order");
        }
        return OrderResponse.from(order);
    }

    private boolean canViewOrder(AuthPrincipal principal, Order order) {
        return switch (principal.role()) {
            case ADMIN -> true;
            case CUSTOMER -> order.getCustomer().getId().equals(principal.userId());
            case RESTAURANT -> order.getRestaurant().getOwnerUser().getId().equals(principal.userId());
            case RIDER -> order.getRider() != null && order.getRider().getUser().getId().equals(principal.userId());
        };
    }
}
