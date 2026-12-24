package com.tomato.tomato_backend.order.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.common.config.AppConfig;
import com.tomato.tomato_backend.common.exception.GlobalExceptionHandler;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.JwtAuthenticationFilter;
import com.tomato.tomato_backend.common.security.JwtService;
import com.tomato.tomato_backend.common.security.RestAccessDeniedHandler;
import com.tomato.tomato_backend.common.security.RestAuthenticationEntryPoint;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.common.security.SecurityConfig;
import com.tomato.tomato_backend.order.service.OrderService;
import com.tomato.tomato_backend.tracking.OrderTrackingService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@WebMvcTest(OrderController.class)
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
class OrderTrackingControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private OrderService orderService;

    @MockitoBean
    private OrderTrackingService trackingService;

    @Test
    void trackingEndpointRequiresJwtAuthentication() throws Exception {
        mockMvc.perform(get("/api/orders/" + UUID.randomUUID() + "/track"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void authenticatedRequestIsDelegatedToTrackingAuthorization() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(trackingService.track(any(AuthPrincipal.class), eq(orderId))).thenReturn(new SseEmitter(60_000L));
        String token = jwtService.generateToken(userId, "customer@tomato.test", Role.CUSTOMER);

        mockMvc.perform(get("/api/orders/" + orderId + "/track")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted());

        verify(trackingService).track(new AuthPrincipal(userId, "customer@tomato.test", Role.CUSTOMER), orderId);
    }
}
