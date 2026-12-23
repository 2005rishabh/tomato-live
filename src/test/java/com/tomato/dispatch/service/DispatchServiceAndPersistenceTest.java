package com.tomato.dispatch.service;

import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.service.AuthorizationService;
import com.tomato.common.exception.ApiException;
import com.tomato.dispatch.dto.AcceptOfferResponse;
import com.tomato.dispatch.offer.DispatchAttemptEntity;
import com.tomato.dispatch.offer.DispatchAttemptRepository;
import com.tomato.dispatch.offer.RiderOfferEntity;
import com.tomato.dispatch.offer.RiderOfferRepository;
import com.tomato.dispatch.offer.RiderOfferStatus;
import com.tomato.dispatch.outbox.OutboxEventEntity;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DispatchServiceAndPersistenceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T16:30:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private OrderRepository orderRepository;
    private RestaurantRepository restaurantRepository;
    private RiderRepository riderRepository;
    private RiderOfferRepository offerRepository;
    private DispatchAttemptRepository attemptRepository;
    private RiderDiscoveryService discoveryService;
    private RiderLocationRedisStore locationStore;
    private OfferPersistenceService persistenceService;
    private DispatchService dispatchService;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        restaurantRepository = mock(RestaurantRepository.class);
        riderRepository = mock(RiderRepository.class);
        offerRepository = mock(RiderOfferRepository.class);
        attemptRepository = mock(DispatchAttemptRepository.class);
        discoveryService = mock(RiderDiscoveryService.class);
        locationStore = mock(RiderLocationRedisStore.class);
        persistenceService = new OfferPersistenceService(
                orderRepository, riderRepository, offerRepository, attemptRepository);
        dispatchService = new DispatchService(
                orderRepository, restaurantRepository, riderRepository, offerRepository,
                discoveryService, locationStore, persistenceService,
                new AuthorizationService(), 30L, FIXED_CLOCK);

        when(orderRepository.save(any(OrderEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(riderRepository.save(any(RiderEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(offerRepository.save(any(RiderOfferEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(attemptRepository.save(any(DispatchAttemptEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void orderReadyHandlerCreatesOnePendingOfferWith30SecondExpiryAndIsIdempotent() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        OrderEntity order = readyOrder(orderId, restaurantId);
        RestaurantEntity restaurant = new RestaurantEntity(restaurantId, UUID.randomUUID(), "Rest", 28.45, 77.02, NOW);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(restaurantRepository.findById(restaurantId)).thenReturn(Optional.of(restaurant));
        when(offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING)).thenReturn(List.of());
        when(offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId)).thenReturn(List.of());
        when(discoveryService.findBestCandidate(28.45, 77.02, Set.of())).thenReturn(Optional.of(riderId));

        OrderReadyDispatchHandler handler = new OrderReadyDispatchHandler(dispatchService);
        assertThat(handler.supports("ORDER_READY")).isTrue();
        assertThat(handler.supports("OTHER")).isFalse();

        handler.handle(new OutboxEventEntity(UUID.randomUUID(), "ORDER_READY", orderId, "{}", NOW));

        ArgumentCaptor<RiderOfferEntity> offerCaptor = ArgumentCaptor.forClass(RiderOfferEntity.class);
        verify(offerRepository).save(offerCaptor.capture());
        RiderOfferEntity created = offerCaptor.getValue();
        assertThat(created.getStatus()).isEqualTo(RiderOfferStatus.PENDING);
        assertThat(created.getRiderId()).isEqualTo(riderId);
        assertThat(created.getExpiresAt()).isEqualTo(NOW.plusSeconds(30));

        // Redelivery while unexpired PENDING offer exists must be a no-op.
        when(offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING)).thenReturn(List.of(created));
        handler.handle(new OutboxEventEntity(UUID.randomUUID(), "ORDER_READY", orderId, "{}", NOW));
        verify(offerRepository).save(any(RiderOfferEntity.class));
    }

    @Test
    void recordsNoCandidateAttemptWhenNoEligibleRiderExists() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        OrderEntity order = readyOrder(orderId, restaurantId);
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, UUID.randomUUID(), "R", 28.45, 77.02, NOW)));
        when(offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING)).thenReturn(List.of());
        when(offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId)).thenReturn(List.of());
        when(discoveryService.findBestCandidate(28.45, 77.02, Set.of())).thenReturn(Optional.empty());

        assertThat(dispatchService.dispatchOrder(orderId)).isEmpty();

        ArgumentCaptor<DispatchAttemptEntity> attemptCaptor = ArgumentCaptor.forClass(DispatchAttemptEntity.class);
        verify(attemptRepository).save(attemptCaptor.capture());
        assertThat(attemptCaptor.getValue().getResult()).isEqualTo("NO_CANDIDATE");
        assertThat(attemptCaptor.getValue().getRiderId()).isNull();
        verify(offerRepository, never()).save(any());
    }

    @Test
    void expiresOverdueOfferAndRedispatchesToNextUntriedRider() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID firstRider = UUID.randomUUID();
        UUID secondRider = UUID.randomUUID();
        OrderEntity order = readyOrder(orderId, restaurantId);
        RiderOfferEntity expiredOffer = new RiderOfferEntity(
                UUID.randomUUID(), orderId, firstRider, RiderOfferStatus.PENDING, NOW.minusSeconds(1), 1, NOW.minusSeconds(31));

        when(offerRepository.findByStatusAndExpiresAtLessThanEqual(RiderOfferStatus.PENDING, NOW))
                .thenReturn(List.of(expiredOffer));
        when(offerRepository.findById(expiredOffer.getId())).thenReturn(Optional.of(expiredOffer));
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, UUID.randomUUID(), "R", 28.45, 77.02, NOW)));
        when(offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING)).thenReturn(List.of());
        when(offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId)).thenReturn(List.of(expiredOffer));
        when(discoveryService.findBestCandidate(28.45, 77.02, Set.of(firstRider)))
                .thenReturn(Optional.of(secondRider));

        int expiredCount = dispatchService.expireOverdueOffers();

        assertThat(expiredCount).isEqualTo(1);
        assertThat(expiredOffer.getStatus()).isEqualTo(RiderOfferStatus.EXPIRED);
        verify(discoveryService).findBestCandidate(28.45, 77.02, Set.of(firstRider));
        verify(offerRepository, org.mockito.Mockito.times(2)).save(any(RiderOfferEntity.class));
    }

    @Test
    void acceptOfferLocksOrderFirstThenRiderAndIncrementsCapacityAtomically() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        OrderEntity order = readyOrder(orderId, UUID.randomUUID());
        RiderEntity rider = new RiderEntity(riderId, riderUserId, 2, 1, NOW);
        RiderOfferEntity offer = new RiderOfferEntity(
                UUID.randomUUID(), orderId, riderId, RiderOfferStatus.PENDING, NOW.plusSeconds(10), 1, NOW);

        when(riderRepository.findById(riderId)).thenReturn(Optional.of(rider));
        when(offerRepository.findById(offer.getId())).thenReturn(Optional.of(offer));
        when(locationStore.isOnline(riderId.toString())).thenReturn(true);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(riderRepository.findByIdForUpdate(riderId)).thenReturn(Optional.of(rider));
        when(offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING)).thenReturn(List.of(offer));

        AcceptOfferResponse response = dispatchService.acceptOffer(
                new JwtPrincipal(riderUserId, Role.RIDER), riderId, offer.getId());

        assertThat(response.status()).isEqualTo("ACCEPTED");
        assertThat(order.getRiderId()).isEqualTo(riderId);
        assertThat(offer.getStatus()).isEqualTo(RiderOfferStatus.ACCEPTED);
        assertThat(rider.getActiveOrders()).isEqualTo(2);

        // Enforce non-negotiable lock order invariant: order row FIRST, rider row SECOND.
        InOrder lockOrder = inOrder(locationStore, orderRepository, riderRepository);
        lockOrder.verify(locationStore).isOnline(riderId.toString());
        lockOrder.verify(orderRepository).findByIdForUpdate(orderId);
        lockOrder.verify(riderRepository).findByIdForUpdate(riderId);
    }

    @Test
    void rejectsLateOfflineAlreadyAssignedAndAtCapacityAcceptanceWith409() {
        UUID orderId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        JwtPrincipal riderPrincipal = new JwtPrincipal(riderUserId, Role.RIDER);
        RiderEntity rider = new RiderEntity(riderId, riderUserId, 1, 0, NOW);
        OrderEntity order = readyOrder(orderId, UUID.randomUUID());

        when(riderRepository.findById(riderId)).thenReturn(Optional.of(rider));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(riderRepository.findByIdForUpdate(riderId)).thenReturn(Optional.of(rider));

        // 1. Offline rider rejected before locking DB rows.
        RiderOfferEntity validOffer = new RiderOfferEntity(
                UUID.randomUUID(), orderId, riderId, RiderOfferStatus.PENDING, NOW.plusSeconds(10), 1, NOW);
        when(offerRepository.findById(validOffer.getId())).thenReturn(Optional.of(validOffer));
        when(locationStore.isOnline(riderId.toString())).thenReturn(false);
        assertConflict(() -> dispatchService.acceptOffer(riderPrincipal, riderId, validOffer.getId()));
        verify(orderRepository, never()).findByIdForUpdate(any());

        // 2. Expired offer (at exact boundary now == expires_at) fails with 409 even before timeout worker runs.
        when(locationStore.isOnline(riderId.toString())).thenReturn(true);
        RiderOfferEntity expiredAtBoundary = new RiderOfferEntity(
                UUID.randomUUID(), orderId, riderId, RiderOfferStatus.PENDING, NOW, 1, NOW.minusSeconds(30));
        when(offerRepository.findById(expiredAtBoundary.getId())).thenReturn(Optional.of(expiredAtBoundary));
        assertConflict(() -> dispatchService.acceptOffer(riderPrincipal, riderId, expiredAtBoundary.getId()));

        // 3. Rider already at capacity fails with 409.
        RiderEntity fullRider = new RiderEntity(riderId, riderUserId, 1, 1, NOW);
        when(riderRepository.findByIdForUpdate(riderId)).thenReturn(Optional.of(fullRider));
        when(offerRepository.findById(validOffer.getId())).thenReturn(Optional.of(validOffer));
        assertConflict(() -> dispatchService.acceptOffer(riderPrincipal, riderId, validOffer.getId()));

        // 4. Order already assigned fails with 409.
        when(riderRepository.findByIdForUpdate(riderId)).thenReturn(Optional.of(rider));
        order.assignRider(UUID.randomUUID(), NOW);
        assertConflict(() -> dispatchService.acceptOffer(riderPrincipal, riderId, validOffer.getId()));
    }

    private static void assertConflict(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    private static OrderEntity readyOrder(UUID orderId, UUID restaurantId) {
        return new OrderEntity(
                orderId, UUID.randomUUID(), restaurantId, OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), NOW);
    }
}
