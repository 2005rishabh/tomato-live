package com.tomato.order.service;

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
import com.tomato.dispatch.outbox.OutboxService;
import com.tomato.dispatch.service.OrderReadyDispatchHandler;
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.entity.IdempotencyKeyEntity;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.IdempotencyKeyRepository;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStateMachine;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceTest {

    private OrderRepository orderRepository;
    private OrderEventRepository orderEventRepository;
    private IdempotencyKeyRepository idempotencyKeyRepository;
    private CustomerRepository customerRepository;
    private RestaurantRepository restaurantRepository;
    private RiderRepository riderRepository;
    private OutboxService outboxService;
    private OrderService orderService;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        orderEventRepository = mock(OrderEventRepository.class);
        idempotencyKeyRepository = mock(IdempotencyKeyRepository.class);
        customerRepository = mock(CustomerRepository.class);
        restaurantRepository = mock(RestaurantRepository.class);
        riderRepository = mock(RiderRepository.class);
        outboxService = mock(OutboxService.class);
        orderService = new OrderService(
                orderRepository,
                orderEventRepository,
                idempotencyKeyRepository,
                customerRepository,
                restaurantRepository,
                riderRepository,
                new AuthorizationService(),
                new MenuPricingService(),
                new OrderRequestHasher(),
                new OrderStateMachine(),
                outboxService,
                mock(ApplicationEventPublisher.class)
        );

        when(idempotencyKeyRepository.claim(
                any(UUID.class), any(UUID.class), anyString(), anyString(), any(UUID.class), any(Instant.class)))
                .thenAnswer(inv -> Optional.of(inv.getArgument(0)));
        when(orderRepository.save(any(OrderEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orderEventRepository.save(any(OrderEventEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createsPlacedPendingOrderAndInitialOrderEvent() {
        UUID userId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        JwtPrincipal principal = new JwtPrincipal(userId, Role.CUSTOMER);
        CustomerEntity customer = new CustomerEntity(customerId, userId, "Alice", Instant.now());

        when(customerRepository.findByUserId(userId)).thenReturn(Optional.of(customer));
        when(restaurantRepository.existsById(restaurantId)).thenReturn(true);

        CreateOrderRequest request = new CreateOrderRequest(
                restaurantId, List.of(new CreateOrderItemRequest("MARGHERITA", 1)));

        OrderResponse response = orderService.createOrder(principal, "idem-1", request);

        assertThat(response.id()).isNotBlank();
        assertThat(response.status()).isEqualTo(OrderStatus.PLACED);
        assertThat(response.paymentStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(response.subtotal()).isEqualByComparingTo(new BigDecimal("300.00"));
        assertThat(response.deliveryFee()).isEqualByComparingTo(new BigDecimal("50.00"));
        assertThat(response.total()).isEqualByComparingTo(new BigDecimal("350.00"));
        assertThat(response.customerId()).isEqualTo(customerId.toString());
        assertThat(response.restaurantId()).isEqualTo(restaurantId.toString());

        ArgumentCaptor<OrderEventEntity> eventCaptor = ArgumentCaptor.forClass(OrderEventEntity.class);
        verify(orderEventRepository).save(eventCaptor.capture());
        OrderEventEntity event = eventCaptor.getValue();
        assertThat(event.getOrderId().toString()).isEqualTo(response.id());
        assertThat(event.getFromStatus()).isNull();
        assertThat(event.getToStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(event.getActorId()).isEqualTo(userId);

        // Atomic idempotency claim must run before order persistence in the same transaction.
        InOrder order = inOrder(idempotencyKeyRepository, orderRepository, orderEventRepository);
        order.verify(idempotencyKeyRepository).claim(
                any(UUID.class), any(UUID.class), anyString(), anyString(), any(UUID.class), any(Instant.class));
        order.verify(orderRepository).save(any(OrderEntity.class));
        order.verify(orderEventRepository).save(any(OrderEventEntity.class));
    }

    @Test
    void rejectsBlankIdempotencyKey() {
        JwtPrincipal principal = new JwtPrincipal(UUID.randomUUID(), Role.CUSTOMER);
        CreateOrderRequest request = new CreateOrderRequest(
                UUID.randomUUID(), List.of(new CreateOrderItemRequest("MARGHERITA", 1)));

        assertThatThrownBy(() -> orderService.createOrder(principal, "   ", request))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsMissingCustomerProfileWith403() {
        UUID userId = UUID.randomUUID();
        when(customerRepository.findByUserId(userId)).thenReturn(Optional.empty());

        CreateOrderRequest request = new CreateOrderRequest(
                UUID.randomUUID(), List.of(new CreateOrderItemRequest("MARGHERITA", 1)));

        assertThatThrownBy(() -> orderService.createOrder(new JwtPrincipal(userId, Role.CUSTOMER), "idem-1", request))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void rejectsUnknownRestaurantWith404() {
        UUID userId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        when(customerRepository.findByUserId(userId))
                .thenReturn(Optional.of(new CustomerEntity(UUID.randomUUID(), userId, "Alice", Instant.now())));
        when(restaurantRepository.existsById(restaurantId)).thenReturn(false);

        CreateOrderRequest request = new CreateOrderRequest(
                restaurantId, List.of(new CreateOrderItemRequest("MARGHERITA", 1)));

        assertThatThrownBy(() -> orderService.createOrder(new JwtPrincipal(userId, Role.CUSTOMER), "idem-1", request))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void returnsOriginalOrderWithoutSideEffectsForSameKeySamePayloadRetry() {
        UUID userId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID originalOrderId = UUID.randomUUID();
        Instant originalTime = Instant.parse("2026-12-23T00:00:00Z");
        CustomerEntity customer = new CustomerEntity(customerId, userId, "Alice", originalTime);

        CreateOrderRequest originalRequest = new CreateOrderRequest(restaurantId, List.of(
                new CreateOrderItemRequest("MARGHERITA", 1),
                new CreateOrderItemRequest("COKE", 1)
        ));
        CreateOrderRequest equivalentRetry = new CreateOrderRequest(restaurantId, List.of(
                new CreateOrderItemRequest("  coke ", 1),
                new CreateOrderItemRequest("margherita", 1)
        ));
        String canonicalHash = new OrderRequestHasher().hash(originalRequest);

        OrderEntity originalOrder = new OrderEntity(
                originalOrderId,
                customerId,
                restaurantId,
                OrderStatus.READY,
                PaymentStatus.PAID,
                new java.math.BigDecimal("360.00"),
                new java.math.BigDecimal("50.00"),
                new java.math.BigDecimal("410.00"),
                originalTime
        );
        IdempotencyKeyEntity existingClaim = new IdempotencyKeyEntity(
                UUID.randomUUID(), customerId, "idem-retry", canonicalHash, originalOrderId, originalTime);

        when(customerRepository.findByUserId(userId)).thenReturn(Optional.of(customer));
        when(restaurantRepository.existsById(restaurantId)).thenReturn(true);
        when(idempotencyKeyRepository.claim(
                any(UUID.class), any(UUID.class), anyString(), anyString(), any(UUID.class), any(Instant.class)))
                .thenReturn(Optional.empty());
        when(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-retry"))
                .thenReturn(Optional.of(existingClaim));
        when(orderRepository.findById(originalOrderId)).thenReturn(Optional.of(originalOrder));

        OrderResponse response = orderService.createOrder(
                new JwtPrincipal(userId, Role.CUSTOMER), "  idem-retry ", equivalentRetry);

        assertThat(response.id()).isEqualTo(originalOrderId.toString());
        assertThat(response.status()).isEqualTo(OrderStatus.READY);
        assertThat(response.paymentStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(response.total()).isEqualByComparingTo("410.00");
        verify(orderRepository, never()).save(any());
        verify(orderEventRepository, never()).save(any());
    }

    @Test
    void rejectsSameKeyDifferentPayloadWith409ConflictWithoutSideEffects() {
        UUID userId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID originalOrderId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");
        CustomerEntity customer = new CustomerEntity(customerId, userId, "Alice", now);

        CreateOrderRequest originalRequest = new CreateOrderRequest(restaurantId, List.of(
                new CreateOrderItemRequest("MARGHERITA", 1)
        ));
        CreateOrderRequest differentPayload = new CreateOrderRequest(restaurantId, List.of(
                new CreateOrderItemRequest("MARGHERITA", 2)
        ));
        String originalHash = new OrderRequestHasher().hash(originalRequest);

        IdempotencyKeyEntity existingClaim = new IdempotencyKeyEntity(
                UUID.randomUUID(), customerId, "idem-conflict", originalHash, originalOrderId, now);

        when(customerRepository.findByUserId(userId)).thenReturn(Optional.of(customer));
        when(restaurantRepository.existsById(restaurantId)).thenReturn(true);
        when(idempotencyKeyRepository.claim(
                any(UUID.class), any(UUID.class), anyString(), anyString(), any(UUID.class), any(Instant.class)))
                .thenReturn(Optional.empty());
        when(idempotencyKeyRepository.findByCustomerIdAndIdempotencyKey(customerId, "idem-conflict"))
                .thenReturn(Optional.of(existingClaim));

        assertThatThrownBy(() -> orderService.createOrder(
                new JwtPrincipal(userId, Role.CUSTOMER), "idem-conflict", differentPayload))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);

        verify(orderRepository, never()).findById(any());
        verify(orderRepository, never()).save(any());
        verify(orderEventRepository, never()).save(any());
    }

    @Test
    void getsOrderForAuthorizedParticipantsAndAdminAndRejectsOthers() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        OrderEntity order = new OrderEntity(
                orderId, customerId, restaurantId, OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        // Set rider_id via reflection to avoid adding a premature mutator before Day 3 assignment.
        try {
            var riderField = OrderEntity.class.getDeclaredField("riderId");
            riderField.setAccessible(true);
            riderField.set(order, riderId);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }

        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", now)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, now)));
        when(riderRepository.findById(riderId))
                .thenReturn(Optional.of(new RiderEntity(riderId, riderUserId, 2, 1, now)));

        assertThat(orderService.getOrder(new JwtPrincipal(customerUserId, Role.CUSTOMER), orderId).id())
                .isEqualTo(orderId.toString());
        assertThat(orderService.getOrder(new JwtPrincipal(restaurantUserId, Role.RESTAURANT), orderId).total())
                .isEqualByComparingTo("350.00");
        assertThat(orderService.getOrder(new JwtPrincipal(riderUserId, Role.RIDER), orderId).riderId())
                .isEqualTo(riderId.toString());
        assertThat(orderService.getOrder(new JwtPrincipal(UUID.randomUUID(), Role.ADMIN), orderId).status())
                .isEqualTo(OrderStatus.READY);

        assertThatThrownBy(() -> orderService.getOrder(new JwtPrincipal(UUID.randomUUID(), Role.CUSTOMER), orderId))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> orderService.getOrder(new JwtPrincipal(UUID.randomUUID(), Role.RESTAURANT), orderId))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> orderService.getOrder(new JwtPrincipal(UUID.randomUUID(), Role.RIDER), orderId))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void returns404WhenOrderDoesNotExist() {
        UUID missingId = UUID.randomUUID();
        when(orderRepository.findById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.getOrder(new JwtPrincipal(UUID.randomUUID(), Role.ADMIN), missingId))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void enforcesForwardLifecyclePlacedToDeliveredWithEvents() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        OrderEntity order = new OrderEntity(
                orderId, customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        try {
            var riderField = OrderEntity.class.getDeclaredField("riderId");
            riderField.setAccessible(true);
            riderField.set(order, riderId);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", now)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, now)));
        RiderEntity riderEntity = new RiderEntity(riderId, riderUserId, 2, 1, now);
        when(riderRepository.findById(riderId)).thenReturn(Optional.of(riderEntity));
        when(riderRepository.findByIdForUpdate(riderId)).thenReturn(Optional.of(riderEntity));
        when(riderRepository.save(any(RiderEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        JwtPrincipal restaurant = new JwtPrincipal(restaurantUserId, Role.RESTAURANT);
        JwtPrincipal rider = new JwtPrincipal(riderUserId, Role.RIDER);

        assertThat(orderService.updateOrderStatus(restaurant, orderId, OrderStatus.ACCEPTED).status())
                .isEqualTo(OrderStatus.ACCEPTED);
        assertThat(orderService.updateOrderStatus(restaurant, orderId, OrderStatus.READY).status())
                .isEqualTo(OrderStatus.READY);
        verify(outboxService).enqueue(
                org.mockito.ArgumentMatchers.eq(OrderReadyDispatchHandler.EVENT_TYPE_ORDER_READY),
                org.mockito.ArgumentMatchers.eq(orderId),
                anyString()
        );
        assertThat(orderService.updateOrderStatus(rider, orderId, OrderStatus.PICKED_UP).status())
                .isEqualTo(OrderStatus.PICKED_UP);
        assertThat(orderService.updateOrderStatus(rider, orderId, OrderStatus.DELIVERED).status())
                .isEqualTo(OrderStatus.DELIVERED);
        assertThat(riderEntity.getActiveOrders()).isZero();
        assertThat(order.isCapacityReleased()).isTrue();

        // Skipping ahead or regressing after terminal state must fail with 409 Conflict.
        assertThatThrownBy(() -> orderService.updateOrderStatus(restaurant, orderId, OrderStatus.READY))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void enforcesDocumentedCancellationRulesThroughOrderService() {
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", now)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, now)));
        when(riderRepository.findById(riderId))
                .thenReturn(Optional.of(new RiderEntity(riderId, riderUserId, 2, 1, now)));

        JwtPrincipal customer = new JwtPrincipal(customerUserId, Role.CUSTOMER);
        JwtPrincipal restaurant = new JwtPrincipal(restaurantUserId, Role.RESTAURANT);
        JwtPrincipal admin = new JwtPrincipal(UUID.randomUUID(), Role.ADMIN);

        // PLACED -> CANCELLED allowed for owning customer (even when PENDING payment), denied for restaurant.
        OrderEntity placed = new OrderEntity(
                UUID.randomUUID(), customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PENDING,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        when(orderRepository.findByIdForUpdate(placed.getId())).thenReturn(Optional.of(placed));
        assertThatThrownBy(() -> orderService.updateOrderStatus(restaurant, placed.getId(), OrderStatus.CANCELLED))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(orderService.updateOrderStatus(customer, placed.getId(), OrderStatus.CANCELLED).status())
                .isEqualTo(OrderStatus.CANCELLED);

        // ACCEPTED -> CANCELLED allowed for owning restaurant, denied for customer.
        OrderEntity accepted = new OrderEntity(
                UUID.randomUUID(), customerId, restaurantId, OrderStatus.ACCEPTED, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        when(orderRepository.findByIdForUpdate(accepted.getId())).thenReturn(Optional.of(accepted));
        assertThatThrownBy(() -> orderService.updateOrderStatus(customer, accepted.getId(), OrderStatus.CANCELLED))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(orderService.updateOrderStatus(restaurant, accepted.getId(), OrderStatus.CANCELLED).status())
                .isEqualTo(OrderStatus.CANCELLED);

        // READY -> CANCELLED allowed for owning restaurant and admin, denied for customer.
        OrderEntity ready = new OrderEntity(
                UUID.randomUUID(), customerId, restaurantId, OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        when(orderRepository.findByIdForUpdate(ready.getId())).thenReturn(Optional.of(ready));
        assertThatThrownBy(() -> orderService.updateOrderStatus(customer, ready.getId(), OrderStatus.CANCELLED))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(orderService.updateOrderStatus(admin, ready.getId(), OrderStatus.CANCELLED).status())
                .isEqualTo(OrderStatus.CANCELLED);

        // PICKED_UP and DELIVERED cannot be cancelled even by admin (409 Conflict).
        for (OrderStatus blocked : new OrderStatus[]{OrderStatus.PICKED_UP, OrderStatus.DELIVERED}) {
            OrderEntity order = new OrderEntity(
                    UUID.randomUUID(), customerId, restaurantId, blocked, PaymentStatus.PAID,
                    new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
            when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));
            assertThatThrownBy(() -> orderService.updateOrderStatus(admin, order.getId(), OrderStatus.CANCELLED))
                    .isInstanceOf(ApiException.class)
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.CONFLICT);
        }
    }

    @Test
    void rejectsPlacedToAcceptedUntilPaymentIsPaidWithoutSideEffects() {
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", now)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, now)));

        JwtPrincipal restaurant = new JwtPrincipal(restaurantUserId, Role.RESTAURANT);
        JwtPrincipal admin = new JwtPrincipal(UUID.randomUUID(), Role.ADMIN);

        for (PaymentStatus unpaid : new PaymentStatus[]{PaymentStatus.PENDING, PaymentStatus.FAILED, PaymentStatus.REFUNDED}) {
            OrderEntity order = new OrderEntity(
                    UUID.randomUUID(), customerId, restaurantId, OrderStatus.PLACED, unpaid,
                    new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
            when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

            assertThatThrownBy(() -> orderService.updateOrderStatus(restaurant, order.getId(), OrderStatus.ACCEPTED))
                    .isInstanceOf(ApiException.class)
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.CONFLICT);
            assertThatThrownBy(() -> orderService.updateOrderStatus(admin, order.getId(), OrderStatus.ACCEPTED))
                    .isInstanceOf(ApiException.class)
                    .extracting(ex -> ((ApiException) ex).getStatus())
                    .isEqualTo(HttpStatus.CONFLICT);
        }

        verify(orderRepository, never()).save(any());
        verify(orderEventRepository, never()).save(any());

        OrderEntity paid = new OrderEntity(
                UUID.randomUUID(), customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        when(orderRepository.findByIdForUpdate(paid.getId())).thenReturn(Optional.of(paid));

        OrderResponse accepted = orderService.updateOrderStatus(restaurant, paid.getId(), OrderStatus.ACCEPTED);
        assertThat(accepted.status()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(accepted.paymentStatus()).isEqualTo(PaymentStatus.PAID);
        verify(orderRepository).save(paid);
        verify(orderEventRepository).save(any(OrderEventEntity.class));
    }

    @Test
    void persistsOrderStatusChangeAndOrderEventInOneTransaction() throws Exception {
        // Verify @Transactional boundary covers both order update and order_events insert.
        var method = OrderService.class.getMethod(
                "updateOrderStatus", JwtPrincipal.class, UUID.class, OrderStatus.class);
        assertThat(method.isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class))
                .isTrue();

        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        OrderEntity order = new OrderEntity(
                orderId, customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", now)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, now)));

        orderService.updateOrderStatus(
                new JwtPrincipal(restaurantUserId, Role.RESTAURANT), orderId, OrderStatus.ACCEPTED);

        ArgumentCaptor<OrderEventEntity> eventCaptor = ArgumentCaptor.forClass(OrderEventEntity.class);
        InOrder inOrder = inOrder(orderRepository, orderEventRepository);
        inOrder.verify(orderRepository).findByIdForUpdate(orderId);
        inOrder.verify(orderRepository).save(order);
        inOrder.verify(orderEventRepository).save(eventCaptor.capture());

        OrderEventEntity event = eventCaptor.getValue();
        assertThat(event.getOrderId()).isEqualTo(orderId);
        assertThat(event.getFromStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(event.getToStatus()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(event.getActorId()).isEqualTo(restaurantUserId);

        // Runtime failure during event write must propagate so Spring rolls back the transaction.
        when(orderEventRepository.save(any(OrderEventEntity.class)))
                .thenThrow(new IllegalStateException("event insert failed"));
        assertThatThrownBy(() -> orderService.updateOrderStatus(
                new JwtPrincipal(restaurantUserId, Role.RESTAURANT), orderId, OrderStatus.READY))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsIllegalTransitionWith409WithoutMutatingOrderOrSavingEvent() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        OrderEntity order = new OrderEntity(
                orderId, customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, UUID.randomUUID(), "Alice", now)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, now)));

        assertThatThrownBy(() -> orderService.updateOrderStatus(
                new JwtPrincipal(restaurantUserId, Role.RESTAURANT), orderId, OrderStatus.DELIVERED))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("PLACED -> DELIVERED")
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.CONFLICT);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PLACED);
        verify(orderRepository, never()).save(any());
        verify(orderEventRepository, never()).save(any());
    }

    @Test
    void repeatedStatusRequestForEveryStatusReturnsCurrentOrderWithoutSideEffects() {
        UUID customerId = UUID.randomUUID();
        UUID customerUserId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        Instant initialTime = Instant.parse("2026-12-23T00:00:00Z");

        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, customerUserId, "Alice", initialTime)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, initialTime)));

        JwtPrincipal restaurant = new JwtPrincipal(restaurantUserId, Role.RESTAURANT);
        JwtPrincipal outsider = new JwtPrincipal(UUID.randomUUID(), Role.CUSTOMER);

        for (OrderStatus status : OrderStatus.values()) {
            OrderEntity order = new OrderEntity(
                    UUID.randomUUID(), customerId, restaurantId, status, PaymentStatus.PAID,
                    new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), initialTime);
            when(orderRepository.findByIdForUpdate(order.getId())).thenReturn(Optional.of(order));

            OrderResponse response = orderService.updateOrderStatus(restaurant, order.getId(), status);

            assertThat(response.id()).isEqualTo(order.getId().toString());
            assertThat(response.status()).isEqualTo(status);
            assertThat(response.total()).isEqualByComparingTo("350.00");
            assertThat(response.updatedAt()).isEqualTo(initialTime);
            assertThat(order.getUpdatedAt()).isEqualTo(initialTime);

            // Repeated no-op requests must still enforce participant authorization.
            assertThatThrownBy(() -> orderService.updateOrderStatus(outsider, order.getId(), status))
                    .isInstanceOf(AccessDeniedException.class);
        }

        verify(orderRepository, never()).save(any());
        verify(orderEventRepository, never()).save(any());
    }

    @Test
    void repeatedStatusTransitionAfterInitialChangeDoesNotDuplicateOrderSaveOrEvent() {
        UUID orderId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        Instant initialTime = Instant.parse("2026-12-23T00:00:00Z");

        OrderEntity order = new OrderEntity(
                orderId, customerId, restaurantId, OrderStatus.PLACED, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), initialTime);
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, UUID.randomUUID(), "Alice", initialTime)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, initialTime)));

        JwtPrincipal restaurant = new JwtPrincipal(restaurantUserId, Role.RESTAURANT);

        OrderResponse first = orderService.updateOrderStatus(restaurant, orderId, OrderStatus.ACCEPTED);
        OrderResponse second = orderService.updateOrderStatus(restaurant, orderId, OrderStatus.ACCEPTED);
        OrderResponse third = orderService.updateOrderStatus(restaurant, orderId, OrderStatus.ACCEPTED);

        assertThat(first.status()).isEqualTo(OrderStatus.ACCEPTED);
        assertThat(second).isEqualTo(first);
        assertThat(third).isEqualTo(first);

        verify(orderRepository, times(1)).save(order);
        verify(orderEventRepository, times(1)).save(any(OrderEventEntity.class));
    }

    @Test
    void releasesRiderCapacityExactlyOnceOnDeliveredAndReadyCancelledWithOrderThenRiderLockOrder() {
        UUID customerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();
        UUID riderUserId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        RiderEntity rider = new RiderEntity(riderId, riderUserId, 2, 2, now);
        when(customerRepository.findById(customerId))
                .thenReturn(Optional.of(new CustomerEntity(customerId, UUID.randomUUID(), "Alice", now)));
        when(restaurantRepository.findById(restaurantId))
                .thenReturn(Optional.of(new RestaurantEntity(restaurantId, restaurantUserId, "Rest", 28.45, 77.02, now)));
        when(riderRepository.findById(riderId)).thenReturn(Optional.of(rider));
        when(riderRepository.findByIdForUpdate(riderId)).thenReturn(Optional.of(rider));
        when(riderRepository.save(any(RiderEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Assigned PICKED_UP -> DELIVERED decrements once; repeated DELIVERED is a no-op.
        OrderEntity deliveredOrder = new OrderEntity(
                UUID.randomUUID(), customerId, restaurantId, OrderStatus.PICKED_UP, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        deliveredOrder.assignRider(riderId, now);
        when(orderRepository.findByIdForUpdate(deliveredOrder.getId())).thenReturn(Optional.of(deliveredOrder));

        JwtPrincipal riderPrincipal = new JwtPrincipal(riderUserId, Role.RIDER);
        orderService.updateOrderStatus(riderPrincipal, deliveredOrder.getId(), OrderStatus.DELIVERED);
        orderService.updateOrderStatus(riderPrincipal, deliveredOrder.getId(), OrderStatus.DELIVERED);

        assertThat(rider.getActiveOrders()).isEqualTo(1);
        assertThat(deliveredOrder.isCapacityReleased()).isTrue();
        InOrder lockOrder = inOrder(orderRepository, riderRepository);
        lockOrder.verify(orderRepository).findByIdForUpdate(deliveredOrder.getId());
        lockOrder.verify(riderRepository).findByIdForUpdate(riderId);

        // 2. Assigned READY -> CANCELLED decrements once; repeated CANCELLED is a no-op.
        OrderEntity cancelledOrder = new OrderEntity(
                UUID.randomUUID(), customerId, restaurantId, OrderStatus.READY, PaymentStatus.PAID,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), now);
        cancelledOrder.assignRider(riderId, now);
        when(orderRepository.findByIdForUpdate(cancelledOrder.getId())).thenReturn(Optional.of(cancelledOrder));

        JwtPrincipal restaurantPrincipal = new JwtPrincipal(restaurantUserId, Role.RESTAURANT);
        orderService.updateOrderStatus(restaurantPrincipal, cancelledOrder.getId(), OrderStatus.CANCELLED);
        orderService.updateOrderStatus(restaurantPrincipal, cancelledOrder.getId(), OrderStatus.CANCELLED);

        assertThat(rider.getActiveOrders()).isZero();
        assertThat(cancelledOrder.isCapacityReleased()).isTrue();
        verify(riderRepository, times(2)).save(rider);
    }
}
