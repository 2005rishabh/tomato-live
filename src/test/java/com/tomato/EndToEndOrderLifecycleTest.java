package com.tomato;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.entity.RestaurantEntity;
import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.auth.entity.Role;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.service.AuthorizationService;
import com.tomato.dispatch.dto.AcceptOfferResponse;
import com.tomato.dispatch.offer.DispatchAttemptEntity;
import com.tomato.dispatch.offer.DispatchAttemptRepository;
import com.tomato.dispatch.offer.RiderOfferEntity;
import com.tomato.dispatch.offer.RiderOfferRepository;
import com.tomato.dispatch.offer.RiderOfferStatus;
import com.tomato.dispatch.outbox.OutboxEventEntity;
import com.tomato.dispatch.outbox.OutboxEventRepository;
import com.tomato.dispatch.outbox.OutboxProperties;
import com.tomato.dispatch.outbox.OutboxService;
import com.tomato.dispatch.service.DispatchService;
import com.tomato.dispatch.service.OfferPersistenceService;
import com.tomato.dispatch.service.OrderReadyDispatchHandler;
import com.tomato.dispatch.service.RiderDiscoveryService;
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.IdempotencyKeyRepository;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.MenuPricingService;
import com.tomato.order.service.OrderRequestHasher;
import com.tomato.order.service.OrderService;
import com.tomato.order.state.OrderStateMachine;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.payment.dto.PaymentWebhookResponse;
import com.tomato.payment.entity.PaymentEntity;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.WebhookEventRepository;
import com.tomato.payment.service.PaymentWebhookService;
import com.tomato.payment.service.PaymentWebhookValidator;
import com.tomato.payment.signature.PaymentWebhookProperties;
import com.tomato.payment.signature.WebhookHmacCalculator;
import com.tomato.payment.signature.WebhookSignatureParser;
import com.tomato.payment.signature.WebhookSignatureVerifier;
import com.tomato.tracking.eta.EtaCalculator;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import com.tomato.tracking.redis.RiderLocationRedisStore.RiderLocationSnapshot;
import com.tomato.tracking.service.OrderTrackingService;
import com.tomato.tracking.sse.OrderTrackingEmitterRegistry;
import com.tomato.tracking.sse.TrackingSnapshot;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Full end-to-end lifecycle test connecting OrderService, PaymentWebhookService,
 * OutboxService, OrderReadyDispatchHandler, DispatchService, OfferPersistenceService,
 * and OrderTrackingService with stateful in-memory repository doubles.
 */
class EndToEndOrderLifecycleTest {

    @Test
    void executesCompleteOrderPaymentOutboxDispatchTrackingPickupAndDeliveryLifecycle() {
        Instant now = Instant.now();
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);

        UUID customerUserId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        CustomerEntity customer = new CustomerEntity(customerId, customerUserId, "Alice", now);
        RestaurantEntity restaurant = new RestaurantEntity(restaurantId, restaurantUserId, "Pasta House", 28.4695, 77.0266, now);
        RiderEntity rider = new RiderEntity(riderId, riderUserId, 2, 0, now);

        Map<UUID, OrderEntity> orders = new HashMap<>();
        List<OrderEventEntity> orderEvents = new ArrayList<>();
        List<OutboxEventEntity> outboxEvents = new ArrayList<>();
        Map<UUID, RiderOfferEntity> offers = new HashMap<>();
        List<DispatchAttemptEntity> attempts = new ArrayList<>();
        List<PaymentEntity> payments = new ArrayList<>();

        OrderRepository orderRepo = mock(OrderRepository.class);
        when(orderRepo.save(any(OrderEntity.class))).thenAnswer(inv -> {
            OrderEntity o = inv.getArgument(0);
            orders.put(o.getId(), o);
            return o;
        });
        when(orderRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(orders.get(inv.getArgument(0))));
        when(orderRepo.findByIdForUpdate(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(orders.get(inv.getArgument(0))));

        OrderEventRepository eventRepo = mock(OrderEventRepository.class);
        when(eventRepo.save(any(OrderEventEntity.class))).thenAnswer(inv -> {
            OrderEventEntity e = inv.getArgument(0);
            orderEvents.add(e);
            return e;
        });
        when(eventRepo.findByOrderIdOrderByCreatedAtAsc(any(UUID.class)))
                .thenAnswer(inv -> orderEvents.stream().filter(e -> e.getOrderId().equals(inv.getArgument(0))).toList());

        IdempotencyKeyRepository idemRepo = mock(IdempotencyKeyRepository.class);
        when(idemRepo.claim(any(), any(), anyString(), anyString(), any(), any()))
                .thenAnswer(inv -> Optional.of(inv.getArgument(0)));

        CustomerRepository customerRepo = mock(CustomerRepository.class);
        when(customerRepo.findByUserId(customerUserId)).thenReturn(Optional.of(customer));
        when(customerRepo.findById(customerId)).thenReturn(Optional.of(customer));

        RestaurantRepository restaurantRepo = mock(RestaurantRepository.class);
        when(restaurantRepo.existsById(restaurantId)).thenReturn(true);
        when(restaurantRepo.findById(restaurantId)).thenReturn(Optional.of(restaurant));

        RiderRepository riderRepo = mock(RiderRepository.class);
        when(riderRepo.findById(riderId)).thenReturn(Optional.of(rider));
        when(riderRepo.findByIdForUpdate(riderId)).thenReturn(Optional.of(rider));
        when(riderRepo.findAllById(any())).thenReturn(List.of(rider));
        when(riderRepo.save(any(RiderEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        OutboxEventRepository outboxRepo = mock(OutboxEventRepository.class);
        when(outboxRepo.save(any(OutboxEventEntity.class))).thenAnswer(inv -> {
            OutboxEventEntity e = inv.getArgument(0);
            outboxEvents.add(e);
            return e;
        });

        RiderOfferRepository offerRepo = mock(RiderOfferRepository.class);
        when(offerRepo.save(any(RiderOfferEntity.class))).thenAnswer(inv -> {
            RiderOfferEntity o = inv.getArgument(0);
            offers.put(o.getId(), o);
            return o;
        });
        when(offerRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(offers.get(inv.getArgument(0))));
        when(offerRepo.findByOrderIdAndStatus(any(UUID.class), any(RiderOfferStatus.class)))
                .thenAnswer(inv -> offers.values().stream()
                        .filter(o -> o.getOrderId().equals(inv.getArgument(0)) && o.getStatus() == inv.getArgument(1))
                        .toList());
        when(offerRepo.findByOrderIdOrderByCreatedAtAsc(any(UUID.class)))
                .thenAnswer(inv -> offers.values().stream()
                        .filter(o -> o.getOrderId().equals(inv.getArgument(0)))
                        .toList());

        DispatchAttemptRepository attemptRepo = mock(DispatchAttemptRepository.class);
        when(attemptRepo.countByOrderId(any(UUID.class)))
                .thenAnswer(inv -> (int) attempts.stream().filter(a -> a.getOrderId().equals(inv.getArgument(0))).count());
        when(attemptRepo.save(any(DispatchAttemptEntity.class))).thenAnswer(inv -> {
            DispatchAttemptEntity a = inv.getArgument(0);
            attempts.add(a);
            return a;
        });

        WebhookEventRepository webhookRepo = mock(WebhookEventRepository.class);
        when(webhookRepo.claim(any(), anyString(), anyString(), any()))
                .thenAnswer(inv -> Optional.of(inv.getArgument(0)));

        PaymentRepository paymentRepo = mock(PaymentRepository.class);
        when(paymentRepo.save(any(PaymentEntity.class))).thenAnswer(inv -> {
            PaymentEntity p = inv.getArgument(0);
            payments.add(p);
            return p;
        });

        RiderLocationRedisStore locationStore = mock(RiderLocationRedisStore.class);
        when(locationStore.isOnline(riderId.toString())).thenReturn(true);
        when(locationStore.findNearbyOnlineRiders(28.4695, 77.0266, 2.0)).thenReturn(List.of(riderId.toString()));
        when(locationStore.getLatestLocation(riderId.toString()))
                .thenReturn(Optional.of(new RiderLocationSnapshot(28.4595, 77.0266, now.minusSeconds(5))));

        AuthorizationService authService = new AuthorizationService();
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        OutboxService outboxService = new OutboxService(
                outboxRepo, publisher, new OutboxProperties(250, 20, 30, 5, 500), clock);
        OrderService orderService = new OrderService(
                orderRepo, eventRepo, idemRepo, customerRepo, restaurantRepo, riderRepo,
                authService, new MenuPricingService(), new OrderRequestHasher(),
                new OrderStateMachine(), outboxService, publisher);

        WebhookHmacCalculator hmac = new WebhookHmacCalculator(new PaymentWebhookProperties("whsec_aiopen_r2_test", 300));
        PaymentWebhookService webhookService = new PaymentWebhookService(
                new WebhookSignatureVerifier(new WebhookSignatureParser(), hmac, 300, clock),
                new PaymentWebhookValidator(new ObjectMapper()),
                webhookRepo, paymentRepo, orderRepo);

        OfferPersistenceService persistence = new OfferPersistenceService(orderRepo, riderRepo, offerRepo, attemptRepo);
        RiderDiscoveryService discovery = new RiderDiscoveryService(locationStore, riderRepo, 2.0, 10.0, 2.0);
        DispatchService dispatchService = new DispatchService(
                orderRepo, restaurantRepo, riderRepo, offerRepo, discovery, locationStore,
                persistence, authService, 30L, clock);
        OrderReadyDispatchHandler dispatchHandler = new OrderReadyDispatchHandler(dispatchService);

        OrderTrackingService trackingService = new OrderTrackingService(
                orderRepo, customerRepo, restaurantRepo, riderRepo, authService, locationStore,
                new EtaCalculator(25.0, 5.0, 2.0), new OrderTrackingEmitterRegistry(), 60L, 300_000L, clock);

        JwtPrincipal customerPrincipal = new JwtPrincipal(customerUserId, Role.CUSTOMER);
        JwtPrincipal restaurantPrincipal = new JwtPrincipal(restaurantUserId, Role.RESTAURANT);
        JwtPrincipal riderPrincipal = new JwtPrincipal(riderUserId, Role.RIDER);

        // 1. Customer creates order (server computes total = 350.00).
        OrderResponse created = orderService.createOrder(
                customerPrincipal, "e2e-key-1",
                new CreateOrderRequest(restaurantId, List.of(new CreateOrderItemRequest("MARGHERITA", 1))));
        UUID orderId = UUID.fromString(created.id());
        assertThat(created.status()).isEqualTo(OrderStatus.PLACED);
        assertThat(created.paymentStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(created.total()).isEqualByComparingTo("350.00");

        // 2. Signed payment webhook marks order PAID and creates one payment record.
        byte[] whBody = """
                {"id":"evt_e2e_1","type":"payment.succeeded","data":{"order_id":"%s","amount":350.00}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8);
        String sig = "t=" + now.getEpochSecond() + ",v1=" + hmac.computeHmacHex(now.getEpochSecond(), whBody);
        PaymentWebhookResponse whResp = webhookService.handleWebhook(whBody, sig);
        assertThat(whResp.status()).isEqualTo("processed");
        assertThat(orders.get(orderId).getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payments).hasSize(1);

        // 3. Restaurant accepts and marks order READY -> enqueues ORDER_READY outbox event.
        assertThat(orderService.updateOrderStatus(restaurantPrincipal, orderId, OrderStatus.ACCEPTED).status())
                .isEqualTo(OrderStatus.ACCEPTED);
        assertThat(orderService.updateOrderStatus(restaurantPrincipal, orderId, OrderStatus.READY).status())
                .isEqualTo(OrderStatus.READY);
        assertThat(outboxEvents).hasSize(1);
        assertThat(outboxEvents.get(0).getEventType()).isEqualTo(OrderReadyDispatchHandler.EVENT_TYPE_ORDER_READY);

        // 4. Dispatch handler consumes outbox event and creates one 30s PENDING offer.
        dispatchHandler.handle(outboxEvents.get(0));
        assertThat(offers).hasSize(1);
        RiderOfferEntity offer = offers.values().iterator().next();
        assertThat(offer.getStatus()).isEqualTo(RiderOfferStatus.PENDING);
        assertThat(offer.getRiderId()).isEqualTo(riderId);

        // 5. Rider accepts offer -> assigns rider & increments active_orders from 0 to 1.
        AcceptOfferResponse accepted = dispatchService.acceptOffer(riderPrincipal, riderId, offer.getId());
        assertThat(accepted.status()).isEqualTo("ACCEPTED");
        assertThat(rider.getActiveOrders()).isEqualTo(1);
        assertThat(orders.get(orderId).getRiderId()).isEqualTo(riderId);

        // 6. Customer tracking snapshot reflects live rider location & Haversine ETA.
        TrackingSnapshot snapshot = trackingService.getAuthorizedSnapshot(customerPrincipal, orderId);
        assertThat(snapshot.status()).isEqualTo(OrderStatus.READY);
        assertThat(snapshot.locationAvailable()).isTrue();
        assertThat(snapshot.riderLat()).isEqualTo(28.4595);
        assertThat(snapshot.etaMinutes()).isNotNull().isPositive();

        // 7. Rider picks up and delivers -> rider capacity returns to 0 exactly once.
        assertThat(orderService.updateOrderStatus(riderPrincipal, orderId, OrderStatus.PICKED_UP).status())
                .isEqualTo(OrderStatus.PICKED_UP);
        assertThat(orderService.updateOrderStatus(riderPrincipal, orderId, OrderStatus.DELIVERED).status())
                .isEqualTo(OrderStatus.DELIVERED);
        assertThat(rider.getActiveOrders()).isZero();
        assertThat(orders.get(orderId).isCapacityReleased()).isTrue();

        // 8. Verify complete ordered event history.
        assertThat(orderEvents).extracting(OrderEventEntity::getToStatus)
                .containsExactly(
                        OrderStatus.PLACED,
                        OrderStatus.ACCEPTED,
                        OrderStatus.READY,
                        OrderStatus.PICKED_UP,
                        OrderStatus.DELIVERED
                );
    }
}
