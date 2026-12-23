package com.tomato.tracking.service;

import java.time.Instant;
import java.util.UUID;

/**
 * Transient real-time location event emitted for each active assigned order when its
 * rider sends a valid location ping. Consumed by Day 4 SSE live tracking.
 */
public record OrderLocationUpdateEvent(
        UUID orderId,
        UUID riderId,
        double latitude,
        double longitude,
        Instant updatedAt
) {
}
