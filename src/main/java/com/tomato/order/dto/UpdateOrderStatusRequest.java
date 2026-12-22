package com.tomato.order.dto;

import com.tomato.order.state.OrderStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateOrderStatusRequest(
        @NotNull(message = "status must not be null")
        OrderStatus status
) {
}
