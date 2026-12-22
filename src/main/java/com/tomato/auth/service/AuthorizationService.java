package com.tomato.auth.service;

import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Reusable ownership and role checks used by order, rider, tracking, and support endpoints.
 */
@Service
public class AuthorizationService {

    public void requireSelfOrAdmin(JwtPrincipal principal, UUID targetUserId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(targetUserId, "targetUserId must not be null");
        if (principal.role() == Role.ADMIN) {
            return;
        }
        if (!principal.userId().equals(targetUserId)) {
            throw new AccessDeniedException("Caller is not authorized for this actor");
        }
    }

    public void requireRoleAndSelfOrAdmin(JwtPrincipal principal, Role requiredRole, UUID targetUserId) {
        Objects.requireNonNull(principal, "principal must not be null");
        Objects.requireNonNull(requiredRole, "requiredRole must not be null");
        if (principal.role() == Role.ADMIN) {
            return;
        }
        if (principal.role() != requiredRole || !principal.userId().equals(targetUserId)) {
            throw new AccessDeniedException("Caller is not authorized for this resource");
        }
    }

    public void requireCustomerOwnership(JwtPrincipal principal, UUID orderCustomerUserId) {
        requireRoleAndSelfOrAdmin(principal, Role.CUSTOMER, orderCustomerUserId);
    }

    public void requireOrderParticipantOrAdmin(
            JwtPrincipal principal,
            UUID customerUserId,
            UUID restaurantUserId,
            UUID assignedRiderUserId
    ) {
        Objects.requireNonNull(principal, "principal must not be null");
        UUID callerId = principal.userId();
        boolean allowed = switch (principal.role()) {
            case ADMIN -> true;
            case CUSTOMER -> callerId.equals(customerUserId);
            case RESTAURANT -> callerId.equals(restaurantUserId);
            case RIDER -> assignedRiderUserId != null && callerId.equals(assignedRiderUserId);
        };
        if (!allowed) {
            throw new AccessDeniedException("Caller is not authorized to access this order");
        }
    }
}
