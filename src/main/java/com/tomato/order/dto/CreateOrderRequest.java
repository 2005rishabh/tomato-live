package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

/**
 * Intentionally omits customer_id, subtotal, total, and payment_status so
 * client-supplied identity, pricing, or payment state can never be trusted.
 */
public record CreateOrderRequest(
        @JsonProperty("restaurant_id")
        @NotNull(message = "restaurant_id must not be null")
        UUID restaurantId,

        @NotEmpty(message = "items must not be empty")
        @Size(max = 50, message = "items must contain at most 50 entries")
        List<@Valid CreateOrderItemRequest> items
) {
}
