package com.tomato.order.service;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.actor.repository.RestaurantRepository;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.common.exception.ApiException;
import com.tomato.order.dto.CreateOrderRequest;
import com.tomato.order.dto.OrderResponse;
import com.tomato.order.entity.IdempotencyKeyEntity;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.IdempotencyKeyRepository;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.service.MenuPricingService.OrderPricing;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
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
    private final MenuPricingService menuPricingService;
    private final OrderRequestHasher orderRequestHasher;

    public OrderService(
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            CustomerRepository customerRepository,
            RestaurantRepository restaurantRepository,
            MenuPricingService menuPricingService,
            OrderRequestHasher orderRequestHasher
    ) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.customerRepository = customerRepository;
        this.restaurantRepository = restaurantRepository;
        this.menuPricingService = menuPricingService;
        this.orderRequestHasher = orderRequestHasher;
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
