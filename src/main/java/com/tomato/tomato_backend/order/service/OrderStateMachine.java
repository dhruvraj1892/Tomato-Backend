package com.tomato.tomato_backend.order.service;

import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.ErrorCode;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.entity.Order;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class OrderStateMachine {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = buildTransitions();

    private static Map<OrderStatus, Set<OrderStatus>> buildTransitions() {
        Map<OrderStatus, Set<OrderStatus>> map = new EnumMap<>(OrderStatus.class);
        map.put(OrderStatus.PLACED, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED));
        map.put(OrderStatus.ACCEPTED, EnumSet.of(OrderStatus.READY, OrderStatus.CANCELLED));
        map.put(OrderStatus.READY, EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED));
        map.put(OrderStatus.PICKED_UP, EnumSet.of(OrderStatus.DELIVERED));
        map.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        map.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));
        return map;
    }

    public boolean isLegalEdge(OrderStatus from, OrderStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * Validates a status change triggered via the HTTP API.
     * Note: PLACED -> ACCEPTED is strictly forbidden here and may only happen via verified payment webhook.
     */
    public void validateApiTransition(Order order, OrderStatus target, UUID callerUserId, Role callerRole) {
        OrderStatus current = order.getStatus();

        if (!isLegalEdge(current, target)) {
            throw ApiException.conflict(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Illegal order transition from " + current + " to " + target);
        }

        if (target == OrderStatus.ACCEPTED) {
            if (order.getPaymentStatus() != PaymentStatus.SUCCEEDED) {
                throw ApiException.conflict(
                        ErrorCode.INVALID_STATE_TRANSITION,
                        "Order cannot transition to ACCEPTED before successful payment");
            }
            throw ApiException.forbidden(
                    "Order acceptance is driven automatically by payment confirmation");
        }

        switch (target) {
            case READY -> validateRestaurantOrAdmin(order, callerUserId, callerRole, "mark order READY");
            case PICKED_UP -> {
                validateAssignedRiderOrAdmin(order, callerUserId, callerRole, "mark order PICKED_UP");
                if (order.getRider() == null) {
                    throw ApiException.conflict(
                            ErrorCode.INVALID_STATE_TRANSITION,
                            "Order must be assigned to a rider before transitioning to PICKED_UP");
                }
            }
            case DELIVERED -> {
                validateAssignedRiderOrAdmin(order, callerUserId, callerRole, "mark order DELIVERED");
                if (order.getRider() == null) {
                    throw ApiException.conflict(
                            ErrorCode.INVALID_STATE_TRANSITION,
                            "Order must be assigned to a rider before transitioning to DELIVERED");
                }
            }
            case CANCELLED -> validateCancellation(order, callerUserId, callerRole);
            default -> throw ApiException.conflict(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Illegal order transition from " + current + " to " + target);
        }
    }

    /**
     * Validates a payment-webhook-driven transition to ACCEPTED.
     */
    public void validatePaymentAccepted(Order order) {
        if (!isLegalEdge(order.getStatus(), OrderStatus.ACCEPTED)) {
            throw ApiException.conflict(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Cannot accept order in status " + order.getStatus());
        }
    }

    private void validateRestaurantOrAdmin(Order order, UUID callerUserId, Role callerRole, String action) {
        if (callerRole == Role.ADMIN) {
            return;
        }
        if (callerRole == Role.RESTAURANT && order.getRestaurant().getOwnerUser().getId().equals(callerUserId)) {
            return;
        }
        throw ApiException.forbidden("Only the owning restaurant or an admin may " + action);
    }

    private void validateAssignedRiderOrAdmin(Order order, UUID callerUserId, Role callerRole, String action) {
        if (callerRole == Role.ADMIN) {
            return;
        }
        if (callerRole == Role.RIDER
                && order.getRider() != null
                && order.getRider().getUser().getId().equals(callerUserId)) {
            return;
        }
        throw ApiException.forbidden("Only the assigned rider or an admin may " + action);
    }

    private void validateCancellation(Order order, UUID callerUserId, Role callerRole) {
        OrderStatus current = order.getStatus();
        switch (callerRole) {
            case ADMIN -> {
                if (current != OrderStatus.PLACED && current != OrderStatus.ACCEPTED && current != OrderStatus.READY) {
                    throw ApiException.conflict(
                            ErrorCode.INVALID_STATE_TRANSITION,
                            "Cannot cancel order in status " + current);
                }
            }
            case RESTAURANT -> {
                if (!order.getRestaurant().getOwnerUser().getId().equals(callerUserId)) {
                    throw ApiException.forbidden("Only the owning restaurant may cancel this order");
                }
                if (current != OrderStatus.PLACED && current != OrderStatus.ACCEPTED) {
                    throw ApiException.conflict(
                            ErrorCode.INVALID_STATE_TRANSITION,
                            "Restaurant cannot cancel order in status " + current);
                }
            }
            case CUSTOMER -> {
                if (!order.getCustomer().getId().equals(callerUserId)) {
                    throw ApiException.forbidden("Only the owning customer may cancel this order");
                }
                if (current == OrderStatus.READY) {
                    throw ApiException.conflict(
                            ErrorCode.INVALID_STATE_TRANSITION,
                            "Customer cannot cancel an order once it is READY");
                }
                if (current == OrderStatus.ACCEPTED && order.getRider() != null) {
                    throw ApiException.conflict(
                            ErrorCode.INVALID_STATE_TRANSITION,
                            "Customer cannot cancel an order after a rider is assigned");
                }
            }
            case RIDER -> throw ApiException.forbidden("Riders are not allowed to cancel orders");
        }
    }
}
