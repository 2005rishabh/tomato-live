package com.tomato.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.support.classifier.DelayReason;
import java.util.List;

/**
 * Response for {@code POST /api/support/ask}.
 * {@code verified_facts} is always constructed by the backend from verified database
 * and Redis state — never copied from the model output.
 */
public record SupportAskResponse(
        String answer,
        @JsonProperty("verified_facts") VerifiedFacts verifiedFacts,
        @JsonProperty("tools_used") List<String> toolsUsed,
        boolean fallback
) {

    public record VerifiedFacts(
            OrderStatus status,
            @JsonProperty("payment_status") PaymentStatus paymentStatus,
            @JsonProperty("delay_reason") DelayReason delayReason,
            @JsonProperty("eta_minutes") Integer etaMinutes,
            @JsonProperty("location_available") boolean locationAvailable,
            @JsonProperty("location_stale") boolean locationStale,
            @JsonProperty("location_age_seconds") Long locationAgeSeconds
    ) {
    }
}
