package com.tomato.tomato_backend.payment.service;

import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.OrderStatusHistory;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import com.tomato.tomato_backend.order.repository.OrderRepository;
import com.tomato.tomato_backend.order.repository.OrderStatusHistoryRepository;
import com.tomato.tomato_backend.order.service.OrderStateMachine;
import com.tomato.tomato_backend.tracking.OrderStatusChangedEvent;
import com.tomato.tomato_backend.payment.dto.PaymentWebhookPayload;
import com.tomato.tomato_backend.payment.dto.PaymentWebhookResponse;
import com.tomato.tomato_backend.payment.entity.PaymentEventStatus;
import com.tomato.tomato_backend.payment.repository.PaymentEventRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PaymentWebhookService {

    public static final String EVENT_PAYMENT_SUCCEEDED = "payment.succeeded";

    private final WebhookSignatureVerifier signatureVerifier;
    private final PaymentEventRepository paymentEventRepository;
    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final OrderStateMachine stateMachine;
    private final JsonMapper jsonMapper;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;

    public PaymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            PaymentEventRepository paymentEventRepository,
            OrderRepository orderRepository,
            OrderStatusHistoryRepository historyRepository,
            OrderStateMachine stateMachine,
            JsonMapper jsonMapper,
            Clock clock,
            ApplicationEventPublisher eventPublisher
    ) {
        this.signatureVerifier = signatureVerifier;
        this.paymentEventRepository = paymentEventRepository;
        this.orderRepository = orderRepository;
        this.historyRepository = historyRepository;
        this.stateMachine = stateMachine;
        this.jsonMapper = jsonMapper;
        this.clock = clock;
        this.eventPublisher = eventPublisher;
    }

    /**
     * Verifies HMAC-SHA256 over the exact raw request bytes before parsing JSON or opening
     * database mutations. Then processes payment.succeeded idempotently inside a transaction.
     */
    @Transactional
    public PaymentWebhookResponse processWebhook(String signatureHeader, byte[] rawBody) {
        // 1. Verify signature on raw bytes first (rejects forged/stale/missing before touching JSON or DB).
        Instant eventTimestamp = signatureVerifier.verifyAndExtractTimestamp(signatureHeader, rawBody);

        // 2. Parse and validate payload.
        PaymentWebhookPayload payload = parsePayload(rawBody);
        validateCommonFields(payload);

        String eventId = payload.id().trim();
        String eventType = payload.type().trim();
        Instant now = clock.instant();

        // 3. Only process payment.succeeded; record other event types idempotently as IGNORED.
        if (!EVENT_PAYMENT_SUCCEEDED.equals(eventType)) {
            UUID refOrderId = payload.data() != null ? payload.data().orderId() : null;
            BigDecimal refAmount = payload.data() != null ? payload.data().amount() : null;
            // Only store order_id if it actually references an existing order (avoid FK failure on unknown orders).
            UUID safeOrderId = (refOrderId != null && orderRepository.existsById(refOrderId)) ? refOrderId : null;
            int inserted = paymentEventRepository.insertIfAbsent(
                    UUID.randomUUID(),
                    eventId,
                    safeOrderId,
                    eventType,
                    refAmount,
                    PaymentEventStatus.IGNORED.name(),
                    eventTimestamp,
                    now);
            String status = inserted == 1 ? "ignored" : "duplicate";
            return new PaymentWebhookResponse(true, status, eventId, safeOrderId);
        }

        // 4. Validate payment.succeeded data fields.
        if (payload.data() == null || payload.data().orderId() == null || payload.data().amount() == null) {
            throw ApiException.badRequest(
                    ErrorCode.VALIDATION_ERROR,
                    "payment.succeeded payload must include data.order_id and data.amount");
        }

        UUID orderId = payload.data().orderId();
        BigDecimal amount = payload.data().amount();

        // 5. Lock order row first to serialize concurrent webhooks targeting the same order.
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> ApiException.notFound("Order not found: " + orderId));

        // 6. Validate exact BigDecimal amount (no floating-point comparisons, no silent rounding).
        if (amount.compareTo(order.getTotal()) != 0) {
            throw ApiException.badRequest(
                    ErrorCode.PAYMENT_AMOUNT_MISMATCH,
                    "Payment amount " + amount + " does not match order total " + order.getTotal());
        }

        // 7. Determine whether this event should transition PLACED -> ACCEPTED or be recorded as IGNORED.
        boolean canAcceptOrder = order.getStatus() == OrderStatus.PLACED
                && order.getPaymentStatus() == PaymentStatus.PENDING;

        PaymentEventStatus eventStatus = canAcceptOrder
                ? PaymentEventStatus.PROCESSED
                : PaymentEventStatus.IGNORED;

        // 8. Atomically insert provider_event_id (prevents duplicate processing across concurrent deliveries).
        int inserted = paymentEventRepository.insertIfAbsent(
                UUID.randomUUID(),
                eventId,
                order.getId(),
                eventType,
                amount,
                eventStatus.name(),
                eventTimestamp,
                now);

        if (inserted == 0) {
            return new PaymentWebhookResponse(true, "duplicate", eventId, order.getId());
        }

        if (!canAcceptOrder) {
            return new PaymentWebhookResponse(true, "ignored", eventId, order.getId());
        }

        // 9. Transition order PLACED -> ACCEPTED and record audit history in the same transaction.
        stateMachine.validatePaymentAccepted(order);
        OrderStatus previous = order.getStatus();
        order.markPaymentSucceeded(now);

        historyRepository.save(new OrderStatusHistory(
                UUID.randomUUID(),
                order.getId(),
                previous,
                OrderStatus.ACCEPTED,
                null,
                null,
                "Payment succeeded (event: " + eventId + ")",
                now));

        eventPublisher.publishEvent(new OrderStatusChangedEvent(order.getId(), now));

        return new PaymentWebhookResponse(true, "processed", eventId, order.getId());
    }

    private PaymentWebhookPayload parsePayload(byte[] rawBody) {
        if (rawBody.length == 0) {
            throw ApiException.badRequest(ErrorCode.MALFORMED_REQUEST, "Webhook body must not be empty");
        }
        try {
            return jsonMapper.readValue(rawBody, PaymentWebhookPayload.class);
        } catch (JacksonException ex) {
            throw ApiException.badRequest(ErrorCode.MALFORMED_REQUEST, "Malformed JSON webhook body");
        }
    }

    private void validateCommonFields(PaymentWebhookPayload payload) {
        if (payload == null || !StringUtils.hasText(payload.id()) || !StringUtils.hasText(payload.type())) {
            throw ApiException.badRequest(
                    ErrorCode.VALIDATION_ERROR,
                    "Webhook payload must include non-blank id and type");
        }
    }
}
