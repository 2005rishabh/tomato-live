package com.tomato.auth.jwt;

import com.tomato.auth.entity.Role;
import java.util.Objects;
import java.util.UUID;

public record JwtPrincipal(UUID userId, Role role) {

    public JwtPrincipal {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(role, "role must not be null");
    }
}
