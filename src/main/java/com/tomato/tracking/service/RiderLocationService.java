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
import com.tomato.tracking.dto.RiderLocationRequest;
import com.tomato.tracking.dto.RiderLocationResponse;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Handles high-frequency rider location pings in Redis without persisting every ping
 * to PostgreSQL and without holding any database locks during Redis network I/O.
 */
@Service
public class RiderLocationService {

    static final Set<OrderStatus> ACTIVE_ASSIGNED_ORDER_STATUSES =
            EnumSet.of(OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP);

    private final RiderRepository riderRepository;
    private final OrderRepository orderRepository;
    private final AuthorizationService authorizationService;
    private final RiderLocationRedisStore locationRedisStore;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    @Autowired
    public RiderLocationService(
            RiderRepository riderRepository,
            OrderRepository orderRepository,
            AuthorizationService authorizationService,
            RiderLocationRedisStore locationRedisStore,
            ApplicationEventPublisher eventPublisher
    ) {
        this(riderRepository, orderRepository, authorizationService, locationRedisStore, eventPublisher, Clock.systemUTC());
    }

    public RiderLocationService(
            RiderRepository riderRepository,
            OrderRepository orderRepository,
            AuthorizationService authorizationService,
            RiderLocationRedisStore locationRedisStore,
            ApplicationEventPublisher eventPublisher,
            Clock clock
    ) {
        this.riderRepository = Objects.requireNonNull(riderRepository, "riderRepository must not be null");
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository must not be null");
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.locationRedisStore = Objects.requireNonNull(locationRedisStore, "locationRedisStore must not be null");
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public RiderLocationResponse updateLocation(
            JwtPrincipal principal,
            UUID riderId,
            RiderLocationRequest request
    ) {
        RiderEntity rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Rider not found"));

        authorizationService.requireRoleAndSelfOrAdmin(principal, Role.RIDER, rider.getUserId());

        if (request == null || request.latitude() == null || request.longitude() == null) {
            throw new IllegalArgumentException("latitude and longitude are required");
        }
        double lat = request.latitude();
        double lng = request.longitude();
        validateCoordinates(lat, lng);

        Instant now = clock.instant();
        // Intentionally NOT @Transactional: never hold DB row locks during Redis calls.
        locationRedisStore.recordLocation(riderId.toString(), lat, lng, now);

        List<OrderEntity> activeOrders =
                orderRepository.findByRiderIdAndStatusIn(riderId, ACTIVE_ASSIGNED_ORDER_STATUSES);
        for (OrderEntity order : activeOrders) {
            eventPublisher.publishEvent(new OrderLocationUpdateEvent(order.getId(), riderId, lat, lng, now));
        }

        return new RiderLocationResponse(riderId.toString(), lat, lng, now, true);
    }

    private static void validateCoordinates(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
            throw new IllegalArgumentException("latitude must be between -90 and 90");
        }
        if (!Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
            throw new IllegalArgumentException("longitude must be between -180 and 180");
        }
    }
}
