package com.tomato.dispatch.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record AcceptOfferResponse(
        @JsonProperty("offer_id") String offerId,
        @JsonProperty("order_id") String orderId,
        @JsonProperty("rider_id") String riderId,
        String status
) {
}
