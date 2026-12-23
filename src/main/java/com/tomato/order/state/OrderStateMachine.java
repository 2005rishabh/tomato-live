package com.tomato.order.state;

import com.tomato.auth.entity.Role;
import com.tomato.common.exception.ApiException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * Explicit order lifecycle state machine matching CONTRACT.md and BLUEPRINT.md.
 *
 * <p>Forward flow: PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED.
 * Cancellation:
 * - PLACED -> CANCELLED (customer or admin)
 * - ACCEPTED -> CANCELLED (restaurant or admin)
 * - READY -> CANCELLED (restaurant or admin; releases assignment if present)
 * - PICKED_UP and DELIVERED cannot be cancelled.
 */
@Component
public class OrderStateMachine {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS;

    static {
        Map<OrderStatus, Set<OrderStatus>> map = new EnumMap<>(OrderStatus.class);
        map.put(OrderStatus.PLACED, EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED));
        map.put(OrderStatus.ACCEPTED, EnumSet.of(OrderStatus.READY, OrderStatus.CANCELLED));
        map.put(OrderStatus.READY, EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED));
        map.put(OrderStatus.PICKED_UP, EnumSet.of(OrderStatus.DELIVERED));
        map.put(OrderStatus.DELIVERED, EnumSet.noneOf(OrderStatus.class));
        map.put(OrderStatus.CANCELLED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED_TRANSITIONS = Map.copyOf(map);
    }

    public boolean isNoOp(OrderStatus from, OrderStatus to) {
        Objects.requireNonNull(from, "from status must not be null");
        Objects.requireNonNull(to, "to status must not be null");
        return from == to;
    }

    public boolean canTransition(OrderStatus from, OrderStatus to) {
        Objects.requireNonNull(from, "from status must not be null");
        Objects.requireNonNull(to, "to status must not be null");
        return ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()).contains(to);
    }

    public Set<OrderStatus> allowedTransitionsFrom(OrderStatus from) {
        Objects.requireNonNull(from, "from status must not be null");
        return Set.copyOf(ALLOWED_TRANSITIONS.getOrDefault(from, Set.of()));
    }

    public void validateTransition(
            OrderStatus from,
            OrderStatus to,
            PaymentStatus paymentStatus,
            Role actorRole
    ) {
        Objects.requireNonNull(from, "from status must not be null");
        Objects.requireNonNull(to, "to status must not be null");
        Objects.requireNonNull(paymentStatus, "paymentStatus must not be null");
        Objects.requireNonNull(actorRole, "actorRole must not be null");

        if (!canTransition(from, to)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Illegal order status transition: " + from + " -> " + to
            );
        }

        if (from == OrderStatus.PLACED && to == OrderStatus.ACCEPTED && paymentStatus != PaymentStatus.PAID) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "Order payment must be PAID before transitioning from PLACED to ACCEPTED"
            );
        }

        if (!isRoleAllowedForTransition(from, to, actorRole)) {
            throw new AccessDeniedException(
                    "Role " + actorRole + " is not allowed to transition order from " + from + " to " + to
            );
        }
    }

    public boolean isRoleAllowedForTransition(OrderStatus from, OrderStatus to, Role actorRole) {
        Objects.requireNonNull(from, "from status must not be null");
        Objects.requireNonNull(to, "to status must not be null");
        Objects.requireNonNull(actorRole, "actorRole must not be null");

        if (actorRole == Role.ADMIN) {
            return true;
        }
        return switch (to) {
            case ACCEPTED, READY -> actorRole == Role.RESTAURANT;
            case PICKED_UP, DELIVERED -> actorRole == Role.RIDER;
            case CANCELLED -> switch (from) {
                case PLACED -> actorRole == Role.CUSTOMER;
                case ACCEPTED, READY -> actorRole == Role.RESTAURANT;
                default -> false;
            };
            case PLACED -> false;
        };
    }

    public boolean requiresRiderCapacityRelease(OrderStatus from, OrderStatus to) {
        return (from == OrderStatus.PICKED_UP && to == OrderStatus.DELIVERED)
                || (from == OrderStatus.READY && to == OrderStatus.CANCELLED);
    }
}
