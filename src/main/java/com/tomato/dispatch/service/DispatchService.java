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
import com.tomato.dispatch.dto.RiderOfferItemResponse;
import com.tomato.dispatch.dto.RiderOffersResponse;
import com.tomato.dispatch.offer.RiderOfferEntity;
import com.tomato.dispatch.offer.RiderOfferRepository;
import com.tomato.dispatch.offer.RiderOfferStatus;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Coordinates rider discovery, offer creation, offer listing, timeout recovery, and
 * atomic acceptance without holding database row locks during Redis calls.
 */
@Service
public class DispatchService {

    private final OrderRepository orderRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final RiderOfferRepository offerRepository;
    private final RiderDiscoveryService riderDiscoveryService;
    private final RiderLocationRedisStore locationRedisStore;
    private final OfferPersistenceService offerPersistenceService;
    private final AuthorizationService authorizationService;
    private final long offerTimeoutSeconds;
    private final Clock clock;

    @Autowired
    public DispatchService(
            OrderRepository orderRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            RiderOfferRepository offerRepository,
            RiderDiscoveryService riderDiscoveryService,
            RiderLocationRedisStore locationRedisStore,
            OfferPersistenceService offerPersistenceService,
            AuthorizationService authorizationService,
            @Value("${app.dispatch.offer-timeout-seconds:30}") long offerTimeoutSeconds
    ) {
        this(orderRepository, restaurantRepository, riderRepository, offerRepository,
                riderDiscoveryService, locationRedisStore, offerPersistenceService,
                authorizationService, offerTimeoutSeconds, Clock.systemUTC());
    }

    public DispatchService(
            OrderRepository orderRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            RiderOfferRepository offerRepository,
            RiderDiscoveryService riderDiscoveryService,
            RiderLocationRedisStore locationRedisStore,
            OfferPersistenceService offerPersistenceService,
            AuthorizationService authorizationService,
            long offerTimeoutSeconds,
            Clock clock
    ) {
        if (offerTimeoutSeconds <= 0) {
            throw new IllegalArgumentException("offerTimeoutSeconds must be > 0");
        }
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository must not be null");
        this.restaurantRepository = Objects.requireNonNull(restaurantRepository, "restaurantRepository must not be null");
        this.riderRepository = Objects.requireNonNull(riderRepository, "riderRepository must not be null");
        this.offerRepository = Objects.requireNonNull(offerRepository, "offerRepository must not be null");
        this.riderDiscoveryService = Objects.requireNonNull(riderDiscoveryService, "riderDiscoveryService must not be null");
        this.locationRedisStore = Objects.requireNonNull(locationRedisStore, "locationRedisStore must not be null");
        this.offerPersistenceService = Objects.requireNonNull(offerPersistenceService, "offerPersistenceService must not be null");
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.offerTimeoutSeconds = offerTimeoutSeconds;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Idempotently dispatches a READY, unassigned order by discovering the best nearby
     * online rider outside any DB lock, then creating one PENDING offer in a short transaction.
     */
    public Optional<RiderOfferEntity> dispatchOrder(UUID orderId) {
        Instant now = clock.instant();
        OrderEntity order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getRiderId() != null) {
            return Optional.empty();
        }

        List<RiderOfferEntity> existingPending =
                offerRepository.findByOrderIdAndStatus(orderId, RiderOfferStatus.PENDING);
        boolean hasUnexpiredPending = existingPending.stream().anyMatch(offer -> !offer.isExpiredAt(now));
        if (hasUnexpiredPending) {
            return Optional.empty();
        }

        RestaurantEntity restaurant = restaurantRepository.findById(order.getRestaurantId()).orElse(null);
        if (restaurant == null) {
            return Optional.empty();
        }

        Set<UUID> previouslyOffered = new HashSet<>();
        for (RiderOfferEntity offer : offerRepository.findByOrderIdOrderByCreatedAtAsc(orderId)) {
            previouslyOffered.add(offer.getRiderId());
        }

        // Redis GEO search runs OUTSIDE any database transaction or row lock.
        Optional<UUID> candidate = riderDiscoveryService.findBestCandidate(
                restaurant.getLatitude(), restaurant.getLongitude(), previouslyOffered);

        return offerPersistenceService.createOfferIfDispatchable(
                orderId, candidate.orElse(null), offerTimeoutSeconds, now);
    }

    /**
     * Expires overdue PENDING offers and retries dispatch for orders that remain READY and unassigned.
     */
    public int expireOverdueOffers() {
        Instant now = clock.instant();
        List<RiderOfferEntity> overdue =
                offerRepository.findByStatusAndExpiresAtLessThanEqual(RiderOfferStatus.PENDING, now);
        int expiredCount = 0;
        Set<UUID> ordersToRedispatch = new HashSet<>();
        for (RiderOfferEntity offer : overdue) {
            Optional<UUID> expiredOrderId = offerPersistenceService.expireOfferIfPending(offer.getId(), now);
            if (expiredOrderId.isPresent()) {
                expiredCount++;
                ordersToRedispatch.add(expiredOrderId.get());
            }
        }
        for (UUID orderId : ordersToRedispatch) {
            dispatchOrder(orderId);
        }
        return expiredCount;
    }

    public RiderOffersResponse listRiderOffers(JwtPrincipal principal, UUID riderId) {
        RiderEntity rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Rider not found"));
        authorizationService.requireRoleAndSelfOrAdmin(principal, Role.RIDER, rider.getUserId());

        List<RiderOfferItemResponse> items = offerRepository
                .findByRiderIdAndStatusAndExpiresAtAfterOrderByCreatedAtAsc(
                        riderId, RiderOfferStatus.PENDING, clock.instant())
                .stream()
                .map(offer -> new RiderOfferItemResponse(
                        offer.getId().toString(),
                        offer.getOrderId().toString()))
                .toList();
        return new RiderOffersResponse(items);
    }

    public AcceptOfferResponse acceptOffer(JwtPrincipal principal, UUID riderId, UUID offerId) {
        RiderEntity rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Rider not found"));
        authorizationService.requireRoleAndSelfOrAdmin(principal, Role.RIDER, rider.getUserId());

        RiderOfferEntity offer = offerRepository.findById(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Offer not found"));
        if (!offer.getRiderId().equals(riderId)) {
            throw new AccessDeniedException("Offer does not belong to this rider");
        }

        // Check Redis online freshness BEFORE opening the DB lock transaction so DB row
        // locks are never held during Redis network I/O.
        if (!locationRedisStore.isOnline(riderId.toString())) {
            throw new ApiException(HttpStatus.CONFLICT, "Rider must be online to accept an offer");
        }

        return offerPersistenceService.acceptOfferAtomically(
                offer.getOrderId(), riderId, offerId, clock.instant());
    }
}
