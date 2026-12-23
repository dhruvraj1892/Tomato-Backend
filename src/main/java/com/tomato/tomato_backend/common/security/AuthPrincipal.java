package com.tomato.tomato_backend.common.security;

import java.util.UUID;

public record AuthPrincipal(
        UUID userId,
        String email,
        Role role
) {}
