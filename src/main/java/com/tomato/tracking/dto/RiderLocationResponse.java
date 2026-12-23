package com.tomato.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record RiderLocationResponse(
        @JsonProperty("rider_id") String riderId,
        double latitude,
        double longitude,
        @JsonProperty("updated_at") Instant updatedAt,
        boolean online
) {
}
