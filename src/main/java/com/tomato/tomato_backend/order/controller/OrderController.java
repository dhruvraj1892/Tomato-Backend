package com.tomato.tomato_backend.order.controller;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.order.dto.CreateOrderRequest;
import com.tomato.tomato_backend.order.dto.OrderResponse;
import com.tomato.tomato_backend.order.dto.UpdateOrderStatusRequest;
import com.tomato.tomato_backend.order.service.OrderService;
import com.tomato.tomato_backend.tracking.OrderTrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Order creation, lifecycle transitions, and lookup")
public class OrderController {

    private final OrderService orderService;
    private final OrderTrackingService orderTrackingService;

    public OrderController(OrderService orderService, OrderTrackingService orderTrackingService) {
        this.orderService = orderService;
        this.orderTrackingService = orderTrackingService;
    }

    @PostMapping
    @Operation(summary = "Create an order idempotently (requires CUSTOMER role and Idempotency-Key header)")
    public ResponseEntity<OrderResponse> createOrder(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request
    ) {
        OrderResponse response = orderService.createOrder(principal, idempotencyKey, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Transition an order's status according to the order state machine")
    public ResponseEntity<OrderResponse> updateStatus(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") UUID orderId,
            @Valid @RequestBody UpdateOrderStatusRequest request
    ) {
        return ResponseEntity.ok(orderService.updateStatus(principal, orderId, request));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get order details")
    public ResponseEntity<OrderResponse> getOrder(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") UUID orderId
    ) {
        return ResponseEntity.ok(orderService.getOrder(principal, orderId));
    }

    @GetMapping(value = "/{id}/track", produces = "text/event-stream")
    @Operation(summary = "Track an order live over SSE",
            description = "Streams tracking, order-status, rider-assigned, rider-location, and heartbeat events. "
                    + "ETA is null until rider location data is available.")
    public SseEmitter trackOrder(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable("id") UUID orderId
    ) {
        return orderTrackingService.track(principal, orderId);
    }
}
