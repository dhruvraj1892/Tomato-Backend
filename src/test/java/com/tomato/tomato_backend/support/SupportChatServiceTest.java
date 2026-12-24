package com.tomato.tomato_backend.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.order.entity.OrderStatus;
import com.tomato.tomato_backend.order.entity.PaymentStatus;
import com.tomato.tomato_backend.rider.entity.RiderStatus;
import com.tomato.tomato_backend.support.dto.SupportChatRequest;
import com.tomato.tomato_backend.support.dto.SupportChatResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SupportChatServiceTest {

    private final UUID orderId = UUID.randomUUID();
    private final AuthPrincipal customer = new AuthPrincipal(UUID.randomUUID(), "customer@test", Role.CUSTOMER);
    private OrderSupportToolService tool;
    private DelayClassificationService delays;
    private SupportLlmClient llm;
    private SupportChatService service;
    private OrderSupportContext context;

    @BeforeEach
    void setUp() {
        tool = mock(OrderSupportToolService.class);
        delays = mock(DelayClassificationService.class);
        llm = mock(SupportLlmClient.class);
        service = new SupportChatService(tool, delays, llm, Clock.fixed(Instant.parse("2026-12-24T12:00:00Z"), ZoneOffset.UTC));
        context = new OrderSupportContext(
                orderId, OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED,
                new OrderSupportContext.RestaurantInfo("Tomato", 15, "READY"),
                new OrderSupportContext.RiderInfo(UUID.randomUUID(), RiderStatus.ONLINE),
                null, 480,
                new OrderSupportContext.OrderTimestamps(Instant.parse("2026-12-24T11:00:00Z"), null, null,
                        Instant.parse("2026-12-24T11:50:00Z"), null, null),
                List.of(), Instant.parse("2026-12-24T12:00:00Z"));
        when(tool.getOrderContext(customer, orderId)).thenReturn(context);
        when(delays.classify(context)).thenReturn(new DelayClassificationResult(
                orderId, DelayClassification.NO_DELAY, DelayConfidence.LOW, "No observed delay.", Instant.now()));
    }

    @Test
    void runsAuthorizedToolBeforeLlmAndRendersOnlyGroundedFacts() {
        when(llm.classifyIntent(eq("Where is my order?"), any(SupportToolResult.class)))
                .thenReturn(Optional.of(SupportIntent.ORDER_LOCATION));

        SupportChatResponse response = service.chat(customer, new SupportChatRequest(orderId, "Where is my order?"));

        verify(tool).getOrderContext(customer, orderId);
        verify(llm).classifyIntent(eq("Where is my order?"), eq(SupportToolResult.orderContext(context)));
        assertThat(response.answer()).contains("PICKED_UP").contains("480 seconds")
                .doesNotContain("invented");
        assertThat(response.answerSource()).isEqualTo(SupportChatResponse.AnswerSource.LLM_INTENT_WITH_GROUNDED_FACTS);
    }

    @Test
    void providerFailureUsesUsefulGroundedFallback() {
        when(llm.classifyIntent(any(), any())).thenThrow(new RuntimeException("timeout"));

        SupportChatResponse response = service.chat(customer, new SupportChatRequest(orderId, "Has my rider picked up my order?"));

        assertThat(response.answerSource()).isEqualTo(SupportChatResponse.AnswerSource.GROUNDED_FALLBACK);
        assertThat(response.answer()).contains("picked up").contains("480 seconds");
    }

    @Test
    void lateQuestionUsesActualDelayClassificationWithoutModelGeneratedFacts() {
        when(llm.classifyIntent(any(), any())).thenReturn(Optional.empty());
        when(delays.classify(context)).thenReturn(new DelayClassificationResult(
                orderId, DelayClassification.DELIVERY_DELAY, DelayConfidence.LOW,
                "Observed pickup timing exceeds the current ETA.", Instant.now()));

        SupportChatResponse response = service.chat(customer, new SupportChatRequest(orderId, "Why is my order late?"));

        assertThat(response.intent()).isEqualTo(SupportIntent.DELAY_EXPLANATION);
        assertThat(response.answer()).contains("Observed pickup timing exceeds the current ETA.")
                .contains("DELIVERY_DELAY");
        assertThat(response.answerSource()).isEqualTo(SupportChatResponse.AnswerSource.GROUNDED_FALLBACK);
    }

    @Test
    void currentStatusAndWhereIsRiderQuestionsRenderGroundedFactsWithoutFabricatingEta() {
        OrderSupportContext missingLocation = new OrderSupportContext(
                orderId, OrderStatus.PICKED_UP, PaymentStatus.SUCCEEDED,
                new OrderSupportContext.RestaurantInfo("Tomato", 15, "READY"),
                new OrderSupportContext.RiderInfo(UUID.randomUUID(), RiderStatus.ONLINE),
                null, null,
                new OrderSupportContext.OrderTimestamps(Instant.parse("2026-12-24T11:00:00Z"), null, null,
                        null, null, null),
                List.of(), Instant.parse("2026-12-24T12:00:00Z"));
        when(tool.getOrderContext(customer, orderId)).thenReturn(missingLocation);
        when(delays.classify(missingLocation)).thenReturn(new DelayClassificationResult(
                orderId, DelayClassification.UNKNOWN, DelayConfidence.LOW, "Insufficient tracking data.", Instant.now()));
        when(llm.classifyIntent(any(), any())).thenReturn(Optional.empty());

        SupportChatResponse statusResponse = service.chat(
                customer, new SupportChatRequest(orderId, "What is my current delivery status?"));
        SupportChatResponse locationResponse = service.chat(
                customer, new SupportChatRequest(orderId, "Where is my rider?"));
        SupportChatResponse pickupResponse = service.chat(
                customer, new SupportChatRequest(orderId, "Has my rider picked up my order?"));

        assertThat(statusResponse.intent()).isEqualTo(SupportIntent.ORDER_STATUS);
        assertThat(statusResponse.answer()).contains("PICKED_UP").contains("SUCCEEDED").contains("not available");
        assertThat(locationResponse.intent()).isEqualTo(SupportIntent.ORDER_LOCATION);
        assertThat(locationResponse.answer()).contains("not currently available").contains("not available");
        assertThat(pickupResponse.intent()).isEqualTo(SupportIntent.RIDER_PICKUP);
        assertThat(pickupResponse.answer()).doesNotContain("null");
    }

    @Test
    void unauthorizedToolAccessStopsBeforeAnyLlmCall() {
        AuthPrincipal otherCustomer = new AuthPrincipal(UUID.randomUUID(), "other@test", Role.CUSTOMER);
        when(tool.getOrderContext(otherCustomer, orderId))
                .thenThrow(com.tomato.tomato_backend.common.exception.ApiException.forbidden("forbidden"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        service.chat(otherCustomer, new SupportChatRequest(orderId, "Where is my order?")))
                .isInstanceOf(com.tomato.tomato_backend.common.exception.ApiException.class);
        org.mockito.Mockito.verifyNoInteractions(llm);
    }

    @Test
    void cancelledAndDeliveredPickupAnswersDoNotPrintNullTimestamps() {
        OrderSupportContext cancelled = new OrderSupportContext(
                orderId, OrderStatus.CANCELLED, PaymentStatus.FAILED,
                new OrderSupportContext.RestaurantInfo("Tomato", 15, "CANCELLED"),
                null, null, 0,
                new OrderSupportContext.OrderTimestamps(Instant.parse("2026-12-24T11:00:00Z"), null, null, null, null, null),
                List.of(), Instant.parse("2026-12-24T12:00:00Z"));
        when(tool.getOrderContext(customer, orderId)).thenReturn(cancelled);
        when(delays.classify(cancelled)).thenReturn(new DelayClassificationResult(
                orderId, DelayClassification.UNKNOWN, DelayConfidence.LOW, "Cancelled.", Instant.now()));
        when(llm.classifyIntent(any(), any())).thenReturn(Optional.empty());

        SupportChatResponse cancelledPickup = service.chat(
                customer, new SupportChatRequest(orderId, "Has my rider picked up my order?"));
        assertThat(cancelledPickup.answer()).contains("cancelled before pickup").doesNotContain("null");
    }
}
