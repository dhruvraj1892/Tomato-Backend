package com.tomato.tomato_backend.support;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.support.dto.SupportChatRequest;
import com.tomato.tomato_backend.support.dto.SupportChatResponse;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Orchestrates one fixed backend tool invocation, optional intent classification, and grounded rendering. */
@Service
public class SupportChatService {

    private final OrderSupportToolService orderTool;
    private final DelayClassificationService delayClassificationService;
    private final SupportLlmClient llmClient;
    private final Clock clock;

    public SupportChatService(
            OrderSupportToolService orderTool,
            DelayClassificationService delayClassificationService,
            SupportLlmClient llmClient,
            Clock clock
    ) {
        this.orderTool = orderTool;
        this.delayClassificationService = delayClassificationService;
        this.llmClient = llmClient;
        this.clock = clock;
    }

    public SupportChatResponse chat(AuthPrincipal principal, SupportChatRequest request) {
        // This is deliberately before any model call: the model never receives unauthorized data.
        OrderSupportContext context = orderTool.getOrderContext(principal, request.orderId());
        DelayClassificationResult delay = delayClassificationService.classify(context);
        Optional<SupportIntent> llmIntent;
        try {
            llmIntent = llmClient.classifyIntent(request.question(), SupportToolResult.orderContext(context));
        } catch (RuntimeException ex) {
            // Third-party provider failure never prevents useful support from actual data.
            llmIntent = Optional.empty();
        }
        SupportIntent intent = llmIntent.orElseGet(() -> ruleBasedIntent(request.question()));
        SupportChatResponse.AnswerSource source = llmIntent.isPresent()
                ? SupportChatResponse.AnswerSource.LLM_INTENT_WITH_GROUNDED_FACTS
                : SupportChatResponse.AnswerSource.GROUNDED_FALLBACK;
        return new SupportChatResponse(
                context.orderId(),
                render(intent, context, delay),
                intent,
                delay,
                source,
                clock.instant());
    }

    public DelayClassificationResult classifyDelay(AuthPrincipal principal, java.util.UUID orderId) {
        return delayClassificationService.classify(orderTool.getOrderContext(principal, orderId));
    }

    private SupportIntent ruleBasedIntent(String question) {
        String normalized = question.toLowerCase(java.util.Locale.ROOT);
        if (normalized.contains("late") || normalized.contains("delay") || normalized.contains("why")) {
            return SupportIntent.DELAY_EXPLANATION;
        }
        if (normalized.contains("pick")) {
            return SupportIntent.RIDER_PICKUP;
        }
        if (normalized.contains("where") || normalized.contains("location") || normalized.contains("eta")) {
            return SupportIntent.ORDER_LOCATION;
        }
        if (normalized.contains("rider")) {
            return SupportIntent.RIDER_PICKUP;
        }
        return SupportIntent.ORDER_STATUS;
    }

    /** Uses only values in the tool result; this is the final fabrication guard. */
    private String render(SupportIntent intent, OrderSupportContext context, DelayClassificationResult delay) {
        return switch (intent) {
            case DELAY_EXPLANATION -> delay.explanation() + " Classification: " + delay.classification()
                    + " (" + delay.confidence() + " confidence).";
            case RIDER_PICKUP -> pickupAnswer(context);
            case ORDER_LOCATION -> locationAnswer(context);
            case ORDER_STATUS -> "Your order is currently " + context.status() + ". Payment status: "
                    + context.paymentStatus() + ". " + statusDetail(context);
        };
    }

    private String pickupAnswer(OrderSupportContext context) {
        if (context.status() == OrderStatus.CANCELLED) {
            return context.timestamps().pickedUpAt() == null
                    ? "Your order was cancelled before pickup." + optionalTimestampSuffix(context.timestamps().cancelledAt())
                    : "Your order was picked up at " + context.timestamps().pickedUpAt()
                            + " and later cancelled" + optionalTimestampSuffix(context.timestamps().cancelledAt());
        }
        if (context.status() == OrderStatus.DELIVERED) {
            String pickedUp = context.timestamps().pickedUpAt() == null
                    ? "Yes. Your rider picked up the order"
                    : "Yes. Your rider picked up the order at " + context.timestamps().pickedUpAt();
            String delivered = context.timestamps().deliveredAt() == null
                    ? " and it has been delivered."
                    : " and it was delivered at " + context.timestamps().deliveredAt() + ".";
            return pickedUp + delivered;
        }
        if (context.status() == OrderStatus.PICKED_UP) {
            String pickedUp = context.timestamps().pickedUpAt() == null
                    ? "Yes. Your rider has picked up the order. "
                    : "Yes. Your rider picked up the order at " + context.timestamps().pickedUpAt() + ". ";
            return pickedUp + etaDetail(context);
        }
        if (context.rider() == null) {
            return "No rider is assigned yet, so the order has not been picked up.";
        }
        return "A rider is assigned, but the order has not been picked up yet. Current status: " + context.status() + ".";
    }

    private String locationAnswer(OrderSupportContext context) {
        if (context.status() == OrderStatus.DELIVERED) {
            return context.timestamps().deliveredAt() == null
                    ? "Your order has been delivered."
                    : "Your order was delivered at " + context.timestamps().deliveredAt() + ".";
        }
        if (context.status() == OrderStatus.CANCELLED) {
            return context.timestamps().cancelledAt() == null
                    ? "Your order was cancelled."
                    : "Your order was cancelled at " + context.timestamps().cancelledAt() + ".";
        }
        if (context.rider() == null) {
            return "Your order is currently " + context.status() + " and no rider has been assigned yet.";
        }
        String location = context.riderLocation() == null
                ? "The rider's latest location is not currently available."
                : "The latest rider location was recorded at " + context.riderLocation().recordedAt() + ".";
        return "Your order is " + context.status() + ". " + location + " " + etaDetail(context);
    }

    private String statusDetail(OrderSupportContext context) {
        return switch (context.status()) {
            case PLACED -> "The restaurant has not started preparation yet.";
            case ACCEPTED -> "The restaurant preparation progress is " + context.restaurant().preparationProgress() + ".";
            case READY -> context.rider() == null
                    ? "The order is ready and awaiting rider assignment."
                    : "The order is ready and a rider is assigned.";
            case PICKED_UP -> "The rider has picked up the order. " + etaDetail(context);
            case DELIVERED -> context.timestamps().deliveredAt() == null
                    ? "It has been delivered."
                    : "It was delivered at " + context.timestamps().deliveredAt() + ".";
            case CANCELLED -> context.timestamps().cancelledAt() == null
                    ? "It has been cancelled."
                    : "It was cancelled at " + context.timestamps().cancelledAt() + ".";
        };
    }

    private String optionalTimestampSuffix(java.time.Instant timestamp) {
        return timestamp == null ? "." : " (cancelled at " + timestamp + ").";
    }

    private String etaDetail(OrderSupportContext context) {
        return context.etaSeconds() == null
                ? "An ETA is not available because current rider location data is unavailable."
                : "Current ETA: " + context.etaSeconds() + " seconds.";
    }
}
