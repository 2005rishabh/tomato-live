package com.tomato.order.state;

import com.tomato.auth.entity.Role;
import com.tomato.common.exception.ApiException;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderStateMachineTest {

    private final OrderStateMachine stateMachine = new OrderStateMachine();

    @Test
    void allowsForwardLifecycleWithPaidPaymentAndAuthorizedRoles() {
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.PLACED, OrderStatus.ACCEPTED, PaymentStatus.PAID, Role.RESTAURANT))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.ACCEPTED, OrderStatus.READY, PaymentStatus.PAID, Role.RESTAURANT))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.READY, OrderStatus.PICKED_UP, PaymentStatus.PAID, Role.RIDER))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.PICKED_UP, OrderStatus.DELIVERED, PaymentStatus.PAID, Role.RIDER))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAcceptWhenPaymentIsNotPaid() {
        for (PaymentStatus status : new PaymentStatus[]{PaymentStatus.PENDING, PaymentStatus.FAILED, PaymentStatus.REFUNDED}) {
            assertThatThrownBy(() -> stateMachine.validateTransition(
                    OrderStatus.PLACED, OrderStatus.ACCEPTED, status, Role.RESTAURANT))
                    .isInstanceOf(ApiException.class)
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.CONFLICT);
        }
    }

    @Test
    void enforcesCancellationPolicyAndTerminalStates() {
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.PLACED, OrderStatus.CANCELLED, PaymentStatus.PENDING, Role.CUSTOMER))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.ACCEPTED, OrderStatus.CANCELLED, PaymentStatus.PAID, Role.RESTAURANT))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.READY, OrderStatus.CANCELLED, PaymentStatus.PAID, Role.RESTAURANT))
                .doesNotThrowAnyException();
        assertThatCode(() -> stateMachine.validateTransition(
                OrderStatus.READY, OrderStatus.CANCELLED, PaymentStatus.PAID, Role.ADMIN))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> stateMachine.validateTransition(
                OrderStatus.PICKED_UP, OrderStatus.CANCELLED, PaymentStatus.PAID, Role.ADMIN))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);
        assertThatThrownBy(() -> stateMachine.validateTransition(
                OrderStatus.DELIVERED, OrderStatus.CANCELLED, PaymentStatus.PAID, Role.ADMIN))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);

        assertThat(stateMachine.allowedTransitionsFrom(OrderStatus.DELIVERED)).isEmpty();
        assertThat(stateMachine.allowedTransitionsFrom(OrderStatus.CANCELLED)).isEmpty();
    }

    @Test
    void rejectsWrongRoleForLegalTransitions() {
        assertThatThrownBy(() -> stateMachine.validateTransition(
                OrderStatus.PLACED, OrderStatus.ACCEPTED, PaymentStatus.PAID, Role.CUSTOMER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> stateMachine.validateTransition(
                OrderStatus.READY, OrderStatus.PICKED_UP, PaymentStatus.PAID, Role.RESTAURANT))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> stateMachine.validateTransition(
                OrderStatus.PLACED, OrderStatus.CANCELLED, PaymentStatus.PENDING, Role.RIDER))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> stateMachine.validateTransition(
                OrderStatus.READY, OrderStatus.CANCELLED, PaymentStatus.PAID, Role.CUSTOMER))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void identifiesRiderCapacityReleaseTransitionsAndNoOps() {
        assertThat(stateMachine.requiresRiderCapacityRelease(OrderStatus.PICKED_UP, OrderStatus.DELIVERED))
                .isTrue();
        assertThat(stateMachine.requiresRiderCapacityRelease(OrderStatus.READY, OrderStatus.CANCELLED))
                .isTrue();
        assertThat(stateMachine.requiresRiderCapacityRelease(OrderStatus.PLACED, OrderStatus.CANCELLED))
                .isFalse();
        assertThat(stateMachine.requiresRiderCapacityRelease(OrderStatus.ACCEPTED, OrderStatus.READY))
                .isFalse();

        for (OrderStatus status : OrderStatus.values()) {
            assertThat(stateMachine.isNoOp(status, status)).isTrue();
        }
        assertThat(stateMachine.isNoOp(OrderStatus.PLACED, OrderStatus.ACCEPTED)).isFalse();
    }

    @Test
    void verifiesEveryLegalAndIllegalPairInFullSixBySixMatrix() {
        Map<OrderStatus, Set<OrderStatus>> expectedLegal = Map.of(
                OrderStatus.PLACED, Set.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED),
                OrderStatus.ACCEPTED, Set.of(OrderStatus.READY, OrderStatus.CANCELLED),
                OrderStatus.READY, Set.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED),
                OrderStatus.PICKED_UP, Set.of(OrderStatus.DELIVERED),
                OrderStatus.DELIVERED, Set.of(),
                OrderStatus.CANCELLED, Set.of()
        );

        int legalCount = 0;
        int illegalCount = 0;

        for (OrderStatus from : OrderStatus.values()) {
            Set<OrderStatus> legalTargets = expectedLegal.get(from);
            for (OrderStatus to : OrderStatus.values()) {
                if (legalTargets.contains(to)) {
                    legalCount++;
                    assertThat(stateMachine.canTransition(from, to))
                            .as("Expected legal transition %s -> %s", from, to)
                            .isTrue();
                    assertThatCode(() -> stateMachine.validateTransition(
                            from, to, PaymentStatus.PAID, Role.ADMIN))
                            .as("Expected ADMIN validation pass for %s -> %s", from, to)
                            .doesNotThrowAnyException();
                } else {
                    illegalCount++;
                    assertThat(stateMachine.canTransition(from, to))
                            .as("Expected illegal transition %s -> %s", from, to)
                            .isFalse();
                    assertThatThrownBy(() -> stateMachine.validateTransition(
                            from, to, PaymentStatus.PAID, Role.ADMIN))
                            .as("Expected 409 Conflict for %s -> %s", from, to)
                            .isInstanceOf(ApiException.class)
                            .extracting(ex -> ((ApiException) ex).getStatus())
                            .isEqualTo(HttpStatus.CONFLICT);
                }
            }
        }

        assertThat(legalCount).isEqualTo(7);
        assertThat(illegalCount).isEqualTo(29);
    }
}
