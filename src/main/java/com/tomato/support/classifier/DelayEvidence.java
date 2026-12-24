package com.tomato.support.classifier;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.util.List;

public record DelayEvidence(
        @JsonProperty("order_id") String orderId,
        OrderStatus status,
        @JsonProperty("payment_status") PaymentStatus paymentStatus,
        @JsonProperty("rider_assigned") boolean riderAssigned,
        @JsonProperty("prep_minutes") Long prepMinutes,
        @JsonProperty("prep_sla_minutes") long prepSlaMinutes,
        @JsonProperty("rider_wait_minutes") Long riderWaitMinutes,
        @JsonProperty("rider_wait_sla_minutes") long riderWaitSlaMinutes,
        @JsonProperty("transit_minutes") Long transitMinutes,
        @JsonProperty("transit_sla_minutes") long transitSlaMinutes,
        @JsonProperty("dispatch_attempts") int dispatchAttempts,
        @JsonProperty("no_candidate_attempts") int noCandidateAttempts,
        @JsonProperty("evidence_event_ids") List<String> evidenceEventIds,
        @JsonProperty("has_sufficient_evidence") boolean hasSufficientEvidence,
        @JsonProperty("deterministic_reason") DelayReason deterministicReason
) {
}
