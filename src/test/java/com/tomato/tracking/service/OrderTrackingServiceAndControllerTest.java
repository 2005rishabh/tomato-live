package com.tomato.tracking.service;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.jwt.JwtService;
import com.tomato.auth.service.AuthorizationService;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.OrderStatusChangedEvent;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.tracking.eta.EtaCalculator;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import com.tomato.tracking.redis.RiderLocationRedisStore.RiderLocationSnapshot;
import com.tomato.tracking.sse.OrderTrackingEmitterRegistry;
import com.tomato.tracking.sse.TrackingSnapshot;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderTrackingServiceAndControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-24T06:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private OrderTrackingService mockedTrackingService;

    private OrderRepository orderRepository;
    private CustomerRepository customerRepository;
    private RestaurantRepository restaurantRepository;
    private RiderRepository riderRepository;
    private RiderLocationRedisStore locationStore;
    private OrderTrackingEmitterRegistry emitterRegistry;
    private OrderTrackingService service;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        customerRepository = mock(CustomerRepository.class);
        restaurantRepository = mock(RestaurantRepository.class);
        riderRepository = mock(RiderRepository.class);
        locationStore = mock(RiderLocationRedisStore.class);
        emitterRegistry = new OrderTrackingEmitterRegistry();
        service = new OrderTrackingService(
                orderRepository, customerRepository, restaurantRepository, riderRepository,
                new AuthorizationService(), locationStore, new EtaCalculator(25.0, 5.0, 2.0),
                emitterRegistry, 60L, 300_000L, Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void enforcesOwnershipAndMarksFreshVsStaleLocationExplicitly() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        OrderEntity order = new OrderEntity(
                orderId, customerId, restaurantId, OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), NOW);
        order.assignRider(riderId, NOW);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", NOW)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, UUID.randomUUID(), "Rest", 28.4695, 77.0266, NOW)));
        when(riderRepository.findById(riderId))
                .thenReturn(Optional.of(new RiderEntity(riderId, UUID.randomUUID(), 2, 1, NOW)));

        // Unauthorized customer rejected.
        assertThatThrownBy(() -> service.getAuthorizedSnapshot(
                new JwtPrincipal(UUID.randomUUID(), Role.CUSTOMER), orderId))
                .isInstanceOf(AccessDeniedException.class);

        // Fresh rider location (10s old) returns coordinates and Haversine ETA.
        when(locationStore.getLatestLocation(riderId.toString()))
                .thenReturn(Optional.of(new RiderLocationSnapshot(28.4595, 77.0266, NOW.minusSeconds(10))));
        TrackingSnapshot fresh = service.getAuthorizedSnapshot(
                new JwtPrincipal(customerUserId, Role.CUSTOMER), orderId);
        assertThat(fresh.locationAvailable()).isTrue();
        assertThat(fresh.locationStale()).isFalse();
        assertThat(fresh.locationAgeSeconds()).isEqualTo(10L);
        assertThat(fresh.riderLat()).isEqualTo(28.4595);
        assertThat(fresh.etaMinutes()).isNotNull().isPositive();
        assertThat(fresh.etaEstimateType()).isEqualTo(EtaCalculator.ESTIMATE_TYPE_HAVERSINE);

        // Stale rider location (120s old > 60s TTL) nulls coordinates and ETA explicitly.
        when(locationStore.getLatestLocation(riderId.toString()))
                .thenReturn(Optional.of(new RiderLocationSnapshot(28.4595, 77.0266, NOW.minusSeconds(120))));
        TrackingSnapshot stale = service.getAuthorizedSnapshot(
                new JwtPrincipal(customerUserId, Role.CUSTOMER), orderId);
        assertThat(stale.locationAvailable()).isFalse();
        assertThat(stale.locationStale()).isTrue();
        assertThat(stale.locationAgeSeconds()).isEqualTo(120L);
        assertThat(stale.riderLat()).isNull();
        assertThat(stale.riderLng()).isNull();
        assertThat(stale.etaMinutes()).isNull();
        assertThat(stale.etaEstimateType()).isEqualTo(EtaCalculator.ESTIMATE_TYPE_UNAVAILABLE);
    }

    @Test
    void broadcastsStatusAndLocationUpdatesAndCleansUpDisconnectedEmitters() {
        UUID orderId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        OrderEntity order = new OrderEntity(
                orderId, UUID.randomUUID(), restaurantId, OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), NOW);
        order.assignRider(riderId, NOW);

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, UUID.randomUUID(), "Rest", 28.46, 77.02, NOW)));
        when(locationStore.getLatestLocation(riderId.toString()))
                .thenReturn(Optional.of(new RiderLocationSnapshot(28.45, 77.02, NOW.minusSeconds(5))));

        SseEmitter emitter = new SseEmitter(60_000L);
        emitterRegistry.register(orderId, emitter);
        assertThat(emitterRegistry.subscriberCount(orderId)).isEqualTo(1);

        // Status and location listeners run cleanly with an active subscriber.
        service.onOrderStatusChanged(new OrderStatusChangedEvent(orderId, OrderStatus.ACCEPTED, OrderStatus.READY, NOW));
        service.onOrderLocationUpdated(new OrderLocationUpdateEvent(orderId, riderId, 28.451, 77.021, NOW));

        // Cleanup removes emitter completely.
        emitterRegistry.remove(orderId, emitter);
        assertThat(emitterRegistry.hasSubscribers(orderId)).isFalse();
        assertThat(emitterRegistry.subscriberCount(orderId)).isZero();
    }

    @Test
    void trackEndpointReturnsEventStreamForAuthorizedCallerAndRejectsUnauthenticated() throws Exception {
        UUID orderId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.CUSTOMER);
        SseEmitter emitter = new SseEmitter(1000L);
        emitter.complete();

        when(mockedTrackingService.subscribe(eq(new JwtPrincipal(userId, Role.CUSTOMER)), eq(orderId)))
                .thenReturn(emitter);

        mockMvc.perform(get("/api/orders/" + orderId + "/track"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/orders/" + orderId + "/track")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk());

        verify(mockedTrackingService).subscribe(any(JwtPrincipal.class), eq(orderId));
    }
}
