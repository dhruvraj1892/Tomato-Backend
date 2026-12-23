package com.tomato.tomato_backend.common.exception;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.tomato_backend.common.config.AppConfig;
import com.tomato.tomato_backend.common.security.AuthPrincipal;
import com.tomato.tomato_backend.common.security.JwtAuthenticationFilter;
import com.tomato.tomato_backend.common.security.JwtService;
import com.tomato.tomato_backend.common.security.RestAccessDeniedHandler;
import com.tomato.tomato_backend.common.security.RestAuthenticationEntryPoint;
import com.tomato.tomato_backend.common.security.Role;
import com.tomato.tomato_backend.common.security.SecurityConfig;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(controllers = SecurityAndErrorHandlerTest.TestController.class)
@ActiveProfiles("test")
@Import({
        AppConfig.class,
        SecurityConfig.class,
        JwtService.class,
        JwtAuthenticationFilter.class,
        RestAuthenticationEntryPoint.class,
        RestAccessDeniedHandler.class,
        GlobalExceptionHandler.class,
        SecurityAndErrorHandlerTest.TestController.class
})
class SecurityAndErrorHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @Test
    void protectedEndpointWithoutTokenReturns401ApiError() throws Exception {
        mockMvc.perform(get("/api/test/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.path").value("/api/test/me"));
    }

    @Test
    void protectedEndpointWithValidTokenSucceeds() throws Exception {
        UUID userId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, "cust@tomato.test", Role.CUSTOMER);

        mockMvc.perform(get("/api/test/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(userId.toString()))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));
    }

    @Test
    void wrongRoleReturns403ApiError() throws Exception {
        String token = jwtService.generateToken(UUID.randomUUID(), "cust@tomato.test", Role.CUSTOMER);

        mockMvc.perform(get("/api/test/admin")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void validationErrorReturns400ApiErrorWithFieldDetails() throws Exception {
        String token = jwtService.generateToken(UUID.randomUUID(), "cust@tomato.test", Role.CUSTOMER);

        mockMvc.perform(post("/api/test/validate")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.name").exists());
    }

    @Test
    void invalidStateTransitionReturns409ApiError() throws Exception {
        String token = jwtService.generateToken(UUID.randomUUID(), "admin@tomato.test", Role.ADMIN);

        mockMvc.perform(get("/api/test/conflict")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.code").value("INVALID_STATE_TRANSITION"));
    }

    @Test
    void invalidBearerTokenReturns401ApiError() throws Exception {
        mockMvc.perform(get("/api/test/me")
                        .header("Authorization", "Bearer not-a-valid-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @RestController
    @RequestMapping("/api/test")
    static class TestController {

        @GetMapping("/me")
        AuthPrincipal me(@AuthenticationPrincipal AuthPrincipal principal) {
            return principal;
        }

        @GetMapping("/admin")
        @PreAuthorize("hasRole('ADMIN')")
        String adminOnly() {
            return "ok";
        }

        @PostMapping("/validate")
        String validate(@Valid @RequestBody SampleRequest body) {
            return body.name();
        }

        @GetMapping("/conflict")
        String conflict() {
            throw ApiException.conflict(ErrorCode.INVALID_STATE_TRANSITION, "Illegal transition");
        }
    }

    record SampleRequest(@NotBlank(message = "must not be blank") String name) {}
}
