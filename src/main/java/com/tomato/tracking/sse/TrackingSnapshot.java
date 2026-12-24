package com.tomato.tracking.sse;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.state.OrderStatus;
import java.time.Instant;

/**
 * Payload emitted for {@code event: tracking_update} on {@code GET /api/orders/{id}/track}.
 * Coordinates and ETA are {@code null} whenever unavailable or stale — never fabricated.
 */
public record TrackingSnapshot(
        @JsonProperty("order_id") String orderId,
        OrderStatus status,
        @JsonProperty("rider_lat") Double riderLat,
        @JsonProperty("rider_lng") Double riderLng,
        @JsonProperty("location_available") boolean locationAvailable,
        @JsonProperty("location_stale") boolean locationStale,
        @JsonProperty("location_age_seconds") Long locationAgeSeconds,
        @JsonProperty("eta_minutes") Integer etaMinutes,
        @JsonProperty("eta_estimate_type") String etaEstimateType,
        @JsonProperty("updated_at") Instant updatedAt
) {
}
