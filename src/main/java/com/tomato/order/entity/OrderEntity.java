package com.tomato.order.entity;

import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class OrderEntity {

    @Id
    private UUID id;

    @Column(name = "customer_id", nullable = false)
    private UUID customerId;

    @Column(name = "restaurant_id", nullable = false)
    private UUID restaurantId;

    @Column(name = "rider_id")
    private UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false, length = 32)
    private PaymentStatus paymentStatus;

    @Column(name = "subtotal", nullable = false, precision = 12, scale = 2)
    private BigDecimal subtotal;

    @Column(name = "delivery_fee", nullable = false, precision = 12, scale = 2)
    private BigDecimal deliveryFee;

    @Column(name = "total", nullable = false, precision = 12, scale = 2)
    private BigDecimal total;

    @Column(name = "capacity_released", nullable = false)
    private boolean capacityReleased;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "estimated_delivery_at")
    private Instant estimatedDeliveryAt;

    protected OrderEntity() {
    }

    public OrderEntity(
            UUID id,
            UUID customerId,
            UUID restaurantId,
            OrderStatus status,
            PaymentStatus paymentStatus,
            BigDecimal subtotal,
            BigDecimal deliveryFee,
            BigDecimal total,
            Instant now
    ) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.customerId = Objects.requireNonNull(customerId, "customerId must not be null");
        this.restaurantId = Objects.requireNonNull(restaurantId, "restaurantId must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.paymentStatus = Objects.requireNonNull(paymentStatus, "paymentStatus must not be null");
        this.subtotal = Objects.requireNonNull(subtotal, "subtotal must not be null");
        this.deliveryFee = Objects.requireNonNull(deliveryFee, "deliveryFee must not be null");
        this.total = Objects.requireNonNull(total, "total must not be null");
        this.capacityReleased = false;
        this.createdAt = Objects.requireNonNull(now, "now must not be null");
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public UUID getRestaurantId() {
        return restaurantId;
    }

    public UUID getRiderId() {
        return riderId;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public PaymentStatus getPaymentStatus() {
        return paymentStatus;
    }

    public BigDecimal getSubtotal() {
        return subtotal;
    }

    public BigDecimal getDeliveryFee() {
        return deliveryFee;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public boolean isCapacityReleased() {
        return capacityReleased;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getEstimatedDeliveryAt() {
        return estimatedDeliveryAt;
    }

    public void transitionTo(OrderStatus newStatus, Instant updatedAt) {
        this.status = Objects.requireNonNull(newStatus, "newStatus must not be null");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    public void markPaid(Instant updatedAt) {
        this.paymentStatus = PaymentStatus.PAID;
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    public void assignRider(UUID riderId, Instant updatedAt) {
        Objects.requireNonNull(riderId, "riderId must not be null");
        if (this.riderId != null) {
            throw new IllegalStateException("Order already has an assigned rider: " + this.id);
        }
        this.riderId = riderId;
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
    }

    /**
     * Marks rider capacity as released for this order. Returns {@code true} only on the
     * first transition from {@code false} to {@code true}, ensuring exact-once release.
     */
    public boolean markCapacityReleased(Instant updatedAt) {
        if (this.capacityReleased) {
            return false;
        }
        this.capacityReleased = true;
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        return true;
    }
}
