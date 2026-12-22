package com.tomato.actor.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record EvalActorsRequest(
        @Min(value = 0, message = "riders must be >= 0")
        @Max(value = 1000, message = "riders must be <= 1000")
        int riders,

        @Min(value = 0, message = "restaurants must be >= 0")
        @Max(value = 500, message = "restaurants must be <= 500")
        int restaurants,

        @Min(value = 0, message = "customers must be >= 0")
        @Max(value = 1000, message = "customers must be <= 1000")
        int customers,

        @NotNull(message = "near must not be null")
        @Valid
        EvalNearRequest near,

        @JsonProperty("rider_capacity")
        @Min(value = 1, message = "rider_capacity must be >= 1")
        @Max(value = 50, message = "rider_capacity must be <= 50")
        int riderCapacity
) {
}
