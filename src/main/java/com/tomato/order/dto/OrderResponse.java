package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;

public record OrderResponse(
        String id,
        OrderStatus status,
        BigDecimal total,
        @JsonProperty("customer_id") String customerId,
        @JsonProperty("restaurant_id") String restaurantId,
        @JsonProperty("rider_id") String riderId,
        @JsonProperty("payment_status") PaymentStatus paymentStatus,
        BigDecimal subtotal,
        @JsonProperty("delivery_fee") BigDecimal deliveryFee,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt
) {
    public OrderResponse {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("order id must not be blank");
        }
        Objects.requireNonNull(status, "order status must not be null");
        Objects.requireNonNull(total, "order total must not be null");
        total = scaleMoney(total);
        subtotal = scaleMoney(subtotal);
        deliveryFee = scaleMoney(deliveryFee);
    }

    private static BigDecimal scaleMoney(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP);
    }
}
