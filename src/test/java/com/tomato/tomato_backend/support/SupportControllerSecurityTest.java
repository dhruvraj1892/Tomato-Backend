package com.tomato.tomato_backend.support;

import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.common.config.AppConfig;
import com.tomato.tomato_backend.common.exception.ApiException;
import com.tomato.tomato_backend.common.exception.GlobalExceptionHandler;
import com.tomato.tomato_backend.common.security.JwtAuthenticationFilter;
import com.tomato.tomato_backend.common.security.JwtService;
import com.tomato.tomato_backend.common.security.RestAccessDeniedHandler;
import com.tomato.tomato_backend.common.security.RestAuthenticationEntryPoint;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.common.security.SecurityConfig;
import com.tomato.tomato_backend.support.dto.SupportChatResponse;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(SupportController.class)
@ActiveProfiles("test")
@Import({
        AppConfig.class,
        SecurityConfig.class,
        JwtService.class,
        JwtAuthenticationFilter.class,
        RestAuthenticationEntryPoint.class,
        RestAccessDeniedHandler.class,
        GlobalExceptionHandler.class
})
class SupportControllerSecurityTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwt;
    @MockitoBean private SupportChatService supportChatService;

    @Test
    void chatEndpointRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/support/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"%s\",\"question\":\"Where is my order?\"}".formatted(UUID.randomUUID())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void authenticatedCustomerCanUseChatEndpoint() throws Exception {
        UUID orderId = UUID.randomUUID();
        org.mockito.Mockito.when(supportChatService.chat(any(), any())).thenReturn(new SupportChatResponse(
                orderId, "Your order is PLACED.", SupportIntent.ORDER_STATUS,
                new DelayClassificationResult(orderId, DelayClassification.NO_DELAY, DelayConfidence.LOW,
                        "No delay.", Instant.now()),
                SupportChatResponse.AnswerSource.GROUNDED_FALLBACK, Instant.now()));

        mockMvc.perform(post("/api/support/chat")
                        .header("Authorization", "Bearer " + jwt.generateToken(
                                UUID.randomUUID(), "customer@test", Role.CUSTOMER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"%s\",\"question\":\"What is the current delivery status?\"}".formatted(orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.answer").value("Your order is PLACED."));
    }

    @Test
    void chatEndpointRejectsInvalidRequestAndPropagatesForbidden() throws Exception {
        String token = jwt.generateToken(UUID.randomUUID(), "customer@test", Role.CUSTOMER);
        mockMvc.perform(post("/api/support/chat")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));

        org.mockito.Mockito.when(supportChatService.chat(any(), any()))
                .thenThrow(ApiException.forbidden("Customers may only access support for their own orders"));

        mockMvc.perform(post("/api/support/chat")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"%s\",\"question\":\"Where is my order?\"}".formatted(UUID.randomUUID())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void delayClassificationEndpointRequiresAuthAndEnforcesOwnership() throws Exception {
        UUID orderId = UUID.randomUUID();
        mockMvc.perform(get("/api/support/orders/" + orderId + "/delay-classification"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        String token = jwt.generateToken(UUID.randomUUID(), "customer@test", Role.CUSTOMER);
        org.mockito.Mockito.when(supportChatService.classifyDelay(any(), org.mockito.ArgumentMatchers.eq(orderId)))
                .thenReturn(new DelayClassificationResult(orderId, DelayClassification.NO_DELAY, DelayConfidence.LOW,
                        "No delay.", Instant.now()));

        mockMvc.perform(get("/api/support/orders/" + orderId + "/delay-classification")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.classification").value("NO_DELAY"));

        org.mockito.Mockito.when(supportChatService.classifyDelay(any(), org.mockito.ArgumentMatchers.eq(orderId)))
                .thenThrow(ApiException.forbidden("Customers may only access support for their own orders"));

        mockMvc.perform(get("/api/support/orders/" + orderId + "/delay-classification")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void askAliasMatchesChatEndpointSecurityAndContract() throws Exception {
        UUID orderId = UUID.randomUUID();
        mockMvc.perform(post("/api/support/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"%s\",\"question\":\"Where is my order?\"}".formatted(orderId)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        org.mockito.Mockito.when(supportChatService.chat(any(), any())).thenReturn(new SupportChatResponse(
                orderId, "Your order is PLACED.", SupportIntent.ORDER_LOCATION,
                new DelayClassificationResult(orderId, DelayClassification.NO_DELAY, DelayConfidence.LOW,
                        "No delay.", Instant.now()),
                SupportChatResponse.AnswerSource.GROUNDED_FALLBACK, Instant.now()));

        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + jwt.generateToken(
                                UUID.randomUUID(), "customer@test", Role.CUSTOMER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order_id\":\"%s\",\"question\":\"Where is my order?\"}".formatted(orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.intent").value("ORDER_LOCATION"));
    }
}
