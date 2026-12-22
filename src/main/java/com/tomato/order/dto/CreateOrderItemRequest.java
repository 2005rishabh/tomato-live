package com.tomato.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record CreateOrderItemRequest(
        @JsonProperty("item_id")
        @NotBlank(message = "item_id must not be blank")
        String itemId,

        @Min(value = 1, message = "quantity must be >= 1")
        @Max(value = 100, message = "quantity must be <= 100")
        int quantity
) {
}
