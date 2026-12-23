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
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.entity.IdempotencyKeyEntity;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.IdempotencyKeyRepository;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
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
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceTest {

    private OrderRepository orderRepository;
    private OrderEventRepository orderEventRepository;
    private IdempotencyKeyRepository idempotencyKeyRepository;
    private CustomerRepository customerRepository;
    private RestaurantRepository restaurantRepository;
    private RiderRepository riderRepository;
    private OrderService orderService;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        orderEventRepository = mock(OrderEventRepository.class);
        idempotencyKeyRepository = mock(IdempotencyKeyRepository.class);
        customerRepository = mock(CustomerRepository.class);
        restaurantRepository = mock(RestaurantRepository.class);
        riderRepository = mock(RiderRepository.class);
        orderService = new OrderService(
                orderRepository,
                orderEventRepository,
                idempotencyKeyRepository,
                customerRepository,
                restaurantRepository,
                riderRepository,
                new AuthorizationService(),
                new MenuPricingService(),
                new OrderRequestHasher()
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
}
