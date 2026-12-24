package com.tomato.order.service;

import com.tomato.order.state.OrderStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * In-process event published after an order status transition is saved.
 * Consumed by SSE live tracking to push real-time updates to subscribers.
 */
public record OrderStatusChangedEvent(
        UUID orderId,
        OrderStatus fromStatus,
        OrderStatus toStatus,
        Instant changedAt
) {
}
