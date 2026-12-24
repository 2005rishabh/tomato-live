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
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.entity.IdempotencyKeyEntity;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.IdempotencyKeyRepository;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.MenuPricingService.OrderPricing;
import com.tomato.order.state.OrderStateMachine;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final CustomerRepository customerRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final AuthorizationService authorizationService;
    private final MenuPricingService menuPricingService;
    private final OrderRequestHasher orderRequestHasher;
    private final OrderStateMachine orderStateMachine;
    private final OutboxService outboxService;
    private final ApplicationEventPublisher eventPublisher;

    public OrderService(
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            AuthorizationService authorizationService,
            MenuPricingService menuPricingService,
            OrderRequestHasher orderRequestHasher,
            OrderStateMachine orderStateMachine,
            OutboxService outboxService,
            ApplicationEventPublisher eventPublisher
    ) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.authorizationService = authorizationService;
        this.menuPricingService = menuPricingService;
        this.orderRequestHasher = orderRequestHasher;
        this.orderStateMachine = orderStateMachine;
        this.outboxService = outboxService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public OrderResponse createOrder(
            JwtPrincipal principal,
            String idempotencyKey,
            CreateOrderRequest request
    ) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header must not be blank");
        }
        String normalizedKey = idempotencyKey.trim();

        CustomerEntity customer = customerRepository.findByUserId(principal.userId())
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "Customer profile not found"));

        if (!restaurantRepository.existsById(request.restaurantId())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Restaurant not found");
        }

        OrderPricing pricing = menuPricingService.calculate(request.items());
        String requestHash = orderRequestHasher.hash(request);
        Instant now = Instant.now();
        UUID orderId = UUID.randomUUID();
        UUID claimId = UUID.randomUUID();

        // Atomic claim via INSERT ... ON CONFLICT DO NOTHING (never check-then-insert).
        // fk_idempotency_keys_order is DEFERRABLE INITIALLY DEFERRED so the order row
        // can be inserted right after in the same transaction.
        Optional<UUID> claimed = idempotencyKeyRepository.claim(
                claimId, customer.getId(), normalizedKey, requestHash, orderId, now);
        if (claimed.isEmpty()) {
            IdempotencyKeyEntity existing = idempotencyKeyRepository
                    .findByCustomerIdAndIdempotencyKey(customer.getId(), normalizedKey)
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.CONFLICT, "Idempotency key conflict; please retry"));
            if (!existing.getRequestHash().equals(requestHash)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "Idempotency-Key was already used with a different request payload"
                );
            }
            OrderEntity originalOrder = orderRepository.findById(existing.getOrderId())
                    .orElseThrow(() -> new ApiException(
                            HttpStatus.CONFLICT, "Existing order for Idempotency-Key is unavailable"));
            return toResponse(originalOrder);
        }

        OrderEntity order = new OrderEntity(
                orderId,
                customer.getId(),
                request.restaurantId(),
                OrderStatus.PLACED,
                PaymentStatus.PENDING,
                pricing.subtotal(),
                pricing.deliveryFee(),
                pricing.total(),
                now
        );
        OrderEntity savedOrder = orderRepository.save(order);

        orderEventRepository.save(new OrderEventEntity(
                UUID.randomUUID(),
                savedOrder.getId(),
                null,
                OrderStatus.PLACED,
                principal.userId(),
                now
        ));

        return toResponse(savedOrder);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(JwtPrincipal principal, UUID orderId) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

        requireParticipantIfNotAdmin(principal, order);
        return toResponse(order);
    }

    @Transactional
    public OrderResponse updateOrderStatus(
            JwtPrincipal principal,
            UUID orderId,
            OrderStatus targetStatus
    ) {
        // Lock order row first across all code paths (lock order: order -> rider).
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

        requireParticipantIfNotAdmin(principal, order);

        OrderStatus previousStatus = order.getStatus();
        if (orderStateMachine.isNoOp(previousStatus, targetStatus)) {
            return toResponse(order);
        }

        orderStateMachine.validateTransition(
                previousStatus, targetStatus, order.getPaymentStatus(), principal.role());

        Instant now = Instant.now();
        order.transitionTo(targetStatus, now);

        // Lock order -> rider invariant: order row is already locked above; lock rider second
        // only when releasing capacity on DELIVERED or eligible READY -> CANCELLED.
        if (order.getRiderId() != null
                && orderStateMachine.requiresRiderCapacityRelease(previousStatus, targetStatus)
                && order.markCapacityReleased(now)) {
            RiderEntity rider = riderRepository.findByIdForUpdate(order.getRiderId())
                    .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "Assigned rider not found"));
            if (rider.getActiveOrders() > 0) {
                rider.decrementActiveOrders();
                riderRepository.save(rider);
            }
        }

        OrderEntity savedOrder = orderRepository.save(order);

        orderEventRepository.save(new OrderEventEntity(
                UUID.randomUUID(),
                savedOrder.getId(),
                previousStatus,
                targetStatus,
                principal.userId(),
                now
        ));

        if (previousStatus == OrderStatus.ACCEPTED && targetStatus == OrderStatus.READY) {
            outboxService.enqueue(
                    OrderReadyDispatchHandler.EVENT_TYPE_ORDER_READY,
                    savedOrder.getId(),
                    "{\"order_id\":\"" + savedOrder.getId() + "\"}"
            );
        }

        eventPublisher.publishEvent(new OrderStatusChangedEvent(
                savedOrder.getId(), previousStatus, targetStatus, now));

        return toResponse(savedOrder);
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

    static OrderResponse toResponse(OrderEntity order) {
        return new OrderResponse(
                order.getId().toString(),
                order.getStatus(),
                order.getTotal(),
                order.getCustomerId().toString(),
                order.getRestaurantId().toString(),
                order.getRiderId() != null ? order.getRiderId().toString() : null,
                order.getPaymentStatus(),
                order.getSubtotal(),
                order.getDeliveryFee(),
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}
