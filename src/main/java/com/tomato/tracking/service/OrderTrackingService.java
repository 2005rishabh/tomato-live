package com.tomato.tracking.service;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.service.AuthorizationService;
import com.tomato.common.exception.ApiException;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.OrderStatusChangedEvent;
import com.tomato.tracking.eta.EtaCalculator;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import com.tomato.tracking.redis.RiderLocationRedisStore.RiderLocationSnapshot;
import com.tomato.tracking.sse.OrderTrackingEmitterRegistry;
import com.tomato.tracking.sse.TrackingSnapshot;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Serves customer/participant-authorized SSE live tracking snapshots and broadcasts
 * status and rider location updates without fabricating stale/missing coordinates or ETA.
 */
@Service
public class OrderTrackingService {

    private final OrderRepository orderRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final AuthorizationService authorizationService;
    private final RiderLocationRedisStore locationRedisStore;
    private final EtaCalculator etaCalculator;
    private final OrderTrackingEmitterRegistry emitterRegistry;
    private final long maxLocationAgeSeconds;
    private final long sseTimeoutMs;
    private final Clock clock;

    @Autowired
    public OrderTrackingService(
            OrderRepository orderRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            AuthorizationService authorizationService,
            RiderLocationRedisStore locationRedisStore,
            EtaCalculator etaCalculator,
            OrderTrackingEmitterRegistry emitterRegistry,
            @Value("${app.rider.location-ttl-seconds:60}") long maxLocationAgeSeconds,
            @Value("${app.tracking.sse-timeout-ms:300000}") long sseTimeoutMs
    ) {
        this(orderRepository, customerRepository, restaurantRepository, riderRepository,
                authorizationService, locationRedisStore, etaCalculator, emitterRegistry,
                maxLocationAgeSeconds, sseTimeoutMs, Clock.systemUTC());
    }

    public OrderTrackingService(
            OrderRepository orderRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            AuthorizationService authorizationService,
            RiderLocationRedisStore locationRedisStore,
            EtaCalculator etaCalculator,
            OrderTrackingEmitterRegistry emitterRegistry,
            long maxLocationAgeSeconds,
            long sseTimeoutMs,
            Clock clock
    ) {
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository must not be null");
        this.customerRepository = Objects.requireNonNull(customerRepository, "customerRepository must not be null");
        this.restaurantRepository = Objects.requireNonNull(restaurantRepository, "restaurantRepository must not be null");
        this.riderRepository = Objects.requireNonNull(riderRepository, "riderRepository must not be null");
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.locationRedisStore = Objects.requireNonNull(locationRedisStore, "locationRedisStore must not be null");
        this.etaCalculator = Objects.requireNonNull(etaCalculator, "etaCalculator must not be null");
        this.emitterRegistry = Objects.requireNonNull(emitterRegistry, "emitterRegistry must not be null");
        this.maxLocationAgeSeconds = maxLocationAgeSeconds;
        this.sseTimeoutMs = sseTimeoutMs;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public SseEmitter subscribe(JwtPrincipal principal, UUID orderId) {
        TrackingSnapshot initial = getAuthorizedSnapshot(principal, orderId);
        SseEmitter emitter = new SseEmitter(sseTimeoutMs);
        emitterRegistry.register(orderId, emitter);
        emitterRegistry.sendSnapshot(orderId, emitter, initial);
        return emitter;
    }

    public TrackingSnapshot getAuthorizedSnapshot(JwtPrincipal principal, UUID orderId) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));
        requireParticipantIfNotAdmin(principal, order);
        return buildSnapshot(order);
    }

    public TrackingSnapshot buildSnapshot(OrderEntity order) {
        Instant now = clock.instant();
        boolean locationAvailable = false;
        boolean locationStale = false;
        Double riderLat = null;
        Double riderLng = null;
        Long locationAgeSeconds = null;

        if (order.getRiderId() != null) {
            Optional<RiderLocationSnapshot> latest = locationRedisStore.getLatestLocation(order.getRiderId().toString());
            if (latest.isPresent()) {
                RiderLocationSnapshot loc = latest.get();
                long ageSeconds = Math.max(0L, Duration.between(loc.updatedAt(), now).getSeconds());
                locationAgeSeconds = ageSeconds;
                if (ageSeconds <= maxLocationAgeSeconds) {
                    locationAvailable = true;
                    riderLat = loc.latitude();
                    riderLng = loc.longitude();
                } else {
                    locationStale = true;
                }
            }
        }

        RestaurantEntity restaurant = restaurantRepository.findById(order.getRestaurantId()).orElse(null);
        Double restLat = restaurant != null ? restaurant.getLatitude() : null;
        Double restLng = restaurant != null ? restaurant.getLongitude() : null;

        Optional<Integer> eta = etaCalculator.estimateMinutes(
                order.getStatus(), locationAvailable, riderLat, riderLng, restLat, restLng, null, null);

        return new TrackingSnapshot(
                order.getId().toString(),
                order.getStatus(),
                riderLat,
                riderLng,
                locationAvailable,
                locationStale,
                locationAgeSeconds,
                eta.orElse(null),
                eta.isPresent() ? EtaCalculator.ESTIMATE_TYPE_HAVERSINE : EtaCalculator.ESTIMATE_TYPE_UNAVAILABLE,
                now
        );
    }

    @EventListener
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        if (!emitterRegistry.hasSubscribers(event.orderId())) {
            return;
        }
        orderRepository.findById(event.orderId())
                .ifPresent(order -> emitterRegistry.broadcast(event.orderId(), buildSnapshot(order)));
    }

    @EventListener
    public void onOrderLocationUpdated(OrderLocationUpdateEvent event) {
        if (!emitterRegistry.hasSubscribers(event.orderId())) {
            return;
        }
        orderRepository.findById(event.orderId())
                .ifPresent(order -> emitterRegistry.broadcast(event.orderId(), buildSnapshot(order)));
    }

    private void requireParticipantIfNotAdmin(JwtPrincipal principal, OrderEntity order) {
        if (principal.role() == Role.ADMIN) {
            return;
        }
        UUID customerUserId = customerRepository.findById(order.getCustomerId())
                .map(CustomerEntity::getUserId)
                .orElse(null);
        UUID restaurantUserId = restaurantRepository.findById(order.getRestaurantId())
                .map(RestaurantEntity::getUserId)
                .orElse(null);
        UUID assignedRiderUserId = order.getRiderId() == null ? null
                : riderRepository.findById(order.getRiderId())
                        .map(RiderEntity::getUserId)
                        .orElse(null);

        authorizationService.requireOrderParticipantOrAdmin(
                principal, customerUserId, restaurantUserId, assignedRiderUserId);
    }
}
