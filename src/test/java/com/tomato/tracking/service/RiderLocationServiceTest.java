package com.tomato.tracking.service;

import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.service.AuthorizationService;
import com.tomato.common.exception.ApiException;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.tracking.dto.RiderLocationRequest;
import com.tomato.tracking.dto.RiderLocationResponse;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RiderLocationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T16:00:00Z");

    private RiderRepository riderRepository;
    private OrderRepository orderRepository;
    private RiderLocationRedisStore locationStore;
    private ApplicationEventPublisher eventPublisher;
    private RiderLocationService service;

    @BeforeEach
    void setUp() {
        riderRepository = mock(RiderRepository.class);
        orderRepository = mock(OrderRepository.class);
        locationStore = mock(RiderLocationRedisStore.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        service = new RiderLocationService(
                riderRepository,
                orderRepository,
                new AuthorizationService(),
                locationStore,
                eventPublisher,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void isNotTransactionalSoRedisIoNeverHoldsDatabaseLocks() throws Exception {
        var method = RiderLocationService.class.getMethod(
                "updateLocation", JwtPrincipal.class, UUID.class, RiderLocationRequest.class);
        assertThat(method.isAnnotationPresent(Transactional.class)).isFalse();
    }

    @Test
    void recordsLocationInRedisPublishesForActiveOrdersAndDoesNotPersistPingToPostgres() {
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        RiderEntity rider = new RiderEntity(riderId, riderUserId, 2, 1, NOW);
        when(riderRepository.findById(riderId)).thenReturn(Optional.of(rider));

        OrderEntity activeOrder = new OrderEntity(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                OrderStatus.PICKED_UP, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), NOW
        );
        when(orderRepository.findByRiderIdAndStatusIn(
                eq(riderId), eq(RiderLocationService.ACTIVE_ASSIGNED_ORDER_STATUSES)))
                .thenReturn(List.of(activeOrder));

        RiderLocationResponse response = service.updateLocation(
                new JwtPrincipal(riderUserId, Role.RIDER),
                riderId,
                new RiderLocationRequest(28.4595, 77.0266)
        );

        assertThat(response.riderId()).isEqualTo(riderId.toString());
        assertThat(response.latitude()).isEqualTo(28.4595);
        assertThat(response.longitude()).isEqualTo(77.0266);
        assertThat(response.updatedAt()).isEqualTo(NOW);
        assertThat(response.online()).isTrue();

        verify(locationStore).recordLocation(riderId.toString(), 28.4595, 77.0266, NOW);
        verify(riderRepository, never()).save(any());
        verify(orderRepository, never()).save(any());

        ArgumentCaptor<OrderLocationUpdateEvent> eventCaptor =
                ArgumentCaptor.forClass(OrderLocationUpdateEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue().orderId()).isEqualTo(activeOrder.getId());
        assertThat(eventCaptor.getValue().riderId()).isEqualTo(riderId);
        assertThat(eventCaptor.getValue().latitude()).isEqualTo(28.4595);
        assertThat(eventCaptor.getValue().longitude()).isEqualTo(77.0266);
        assertThat(eventCaptor.getValue().updatedAt()).isEqualTo(NOW);
    }

    @Test
    void allowsAdminAndRejectsOtherRiderAndUnknownRider() {
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        when(riderRepository.findById(riderId))
                .thenReturn(Optional.of(new RiderEntity(riderId, riderUserId, 2, 0, NOW)));
        when(orderRepository.findByRiderIdAndStatusIn(eq(riderId), any())).thenReturn(List.of());

        RiderLocationResponse adminResp = service.updateLocation(
                new JwtPrincipal(UUID.randomUUID(), Role.ADMIN),
                riderId,
                new RiderLocationRequest(28.45, 77.02)
        );
        assertThat(adminResp.online()).isTrue();

        assertThatThrownBy(() -> service.updateLocation(
                new JwtPrincipal(UUID.randomUUID(), Role.RIDER),
                riderId,
                new RiderLocationRequest(28.45, 77.02)
        )).isInstanceOf(AccessDeniedException.class);

        UUID unknownId = UUID.randomUUID();
        when(riderRepository.findById(unknownId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateLocation(
                new JwtPrincipal(UUID.randomUUID(), Role.ADMIN),
                unknownId,
                new RiderLocationRequest(28.45, 77.02)
        )).isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void rejectsOutOfBoundsAndNonFiniteCoordinatesBeforeCallingRedis() {
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        when(riderRepository.findById(riderId))
                .thenReturn(Optional.of(new RiderEntity(riderId, riderUserId, 2, 0, NOW)));
        JwtPrincipal rider = new JwtPrincipal(riderUserId, Role.RIDER);

        assertThatThrownBy(() -> service.updateLocation(rider, riderId, new RiderLocationRequest(91.0, 77.0)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateLocation(rider, riderId, new RiderLocationRequest(28.0, 181.0)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateLocation(rider, riderId, new RiderLocationRequest(Double.NaN, 77.0)))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(locationStore, eventPublisher);
    }
}
