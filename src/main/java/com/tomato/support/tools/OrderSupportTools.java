package com.tomato.support.tools;

import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.support.classifier.DelayEvidence;
import com.tomato.support.classifier.DelayEvidenceService;
import com.tomato.tracking.service.OrderTrackingService;
import com.tomato.tracking.sse.TrackingSnapshot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Request-scoped, read-only, allowlisted backend tools bound strictly to a single
 * already-authorized customer order.
 *
 * <p>Gemini cannot pass an arbitrary {@code order_id}, run SQL, execute Redis commands,
 * or mutate any order or payment state.
 */
public class OrderSupportTools {

    public static final String TOOL_GET_ORDER_DETAILS = "getOrderDetails";
    public static final String TOOL_GET_ORDER_TIMELINE = "getOrderTimeline";
    public static final String TOOL_GET_RIDER_LOCATION = "getRiderLocation";
    public static final String TOOL_GET_DELAY_EVIDENCE = "getDelayEvidence";

    public static final Set<String> ALLOWLIST = Set.of(
            TOOL_GET_ORDER_DETAILS,
            TOOL_GET_ORDER_TIMELINE,
            TOOL_GET_RIDER_LOCATION,
            TOOL_GET_DELAY_EVIDENCE
    );

    private final OrderEntity authorizedOrder;
    private final OrderEventRepository orderEventRepository;
    private final OrderTrackingService trackingService;
    private final DelayEvidenceService delayEvidenceService;

    public OrderSupportTools(
            OrderEntity authorizedOrder,
            OrderEventRepository orderEventRepository,
            OrderTrackingService trackingService,
            DelayEvidenceService delayEvidenceService
    ) {
        this.authorizedOrder = Objects.requireNonNull(authorizedOrder, "authorizedOrder must not be null");
        this.orderEventRepository = Objects.requireNonNull(orderEventRepository, "orderEventRepository must not be null");
        this.trackingService = Objects.requireNonNull(trackingService, "trackingService must not be null");
        this.delayEvidenceService = Objects.requireNonNull(delayEvidenceService, "delayEvidenceService must not be null");
    }

    public Map<String, Object> executeTool(String toolName) {
        if (toolName == null || !ALLOWLIST.contains(toolName)) {
            throw new IllegalArgumentException("Disallowed support tool: " + toolName);
        }
        return switch (toolName) {
            case TOOL_GET_ORDER_DETAILS -> getOrderDetails();
            case TOOL_GET_ORDER_TIMELINE -> getOrderTimeline();
            case TOOL_GET_RIDER_LOCATION -> getRiderLocation();
            case TOOL_GET_DELAY_EVIDENCE -> getDelayEvidence();
            default -> throw new IllegalArgumentException("Disallowed support tool: " + toolName);
        };
    }

    public Map<String, Object> getOrderDetails() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", authorizedOrder.getId().toString());
        result.put("status", authorizedOrder.getStatus().name());
        result.put("payment_status", authorizedOrder.getPaymentStatus().name());
        result.put("total", authorizedOrder.getTotal().toPlainString());
        result.put("rider_assigned", authorizedOrder.getRiderId() != null);
        result.put("created_at", authorizedOrder.getCreatedAt().toString());
        result.put("updated_at", authorizedOrder.getUpdatedAt().toString());
        return result;
    }

    public Map<String, Object> getOrderTimeline() {
        List<OrderEventEntity> events =
                orderEventRepository.findByOrderIdOrderByCreatedAtAsc(authorizedOrder.getId());
        List<Map<String, Object>> timeline = events.stream()
                .map(event -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("event_id", event.getId().toString());
                    item.put("from_status", event.getFromStatus() != null ? event.getFromStatus().name() : null);
                    item.put("to_status", event.getToStatus().name());
                    item.put("created_at", event.getCreatedAt().toString());
                    return item;
                })
                .toList();
        return Map.of("order_id", authorizedOrder.getId().toString(), "events", timeline);
    }

    public Map<String, Object> getRiderLocation() {
        TrackingSnapshot snapshot = trackingService.buildSnapshot(authorizedOrder);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", snapshot.orderId());
        result.put("status", snapshot.status().name());
        result.put("rider_assigned", authorizedOrder.getRiderId() != null);
        result.put("location_available", snapshot.locationAvailable());
        result.put("location_stale", snapshot.locationStale());
        result.put("location_age_seconds", snapshot.locationAgeSeconds());
        result.put("rider_lat", snapshot.riderLat());
        result.put("rider_lng", snapshot.riderLng());
        result.put("eta_minutes", snapshot.etaMinutes());
        result.put("eta_estimate_type", snapshot.etaEstimateType());
        return result;
    }

    public Map<String, Object> getDelayEvidence() {
        DelayEvidence evidence = delayEvidenceService.collectEvidence(authorizedOrder);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", evidence.orderId());
        result.put("status", evidence.status().name());
        result.put("payment_status", evidence.paymentStatus().name());
        result.put("prep_minutes", evidence.prepMinutes());
        result.put("prep_sla_minutes", evidence.prepSlaMinutes());
        result.put("rider_wait_minutes", evidence.riderWaitMinutes());
        result.put("rider_wait_sla_minutes", evidence.riderWaitSlaMinutes());
        result.put("transit_minutes", evidence.transitMinutes());
        result.put("transit_sla_minutes", evidence.transitSlaMinutes());
        result.put("dispatch_attempts", evidence.dispatchAttempts());
        result.put("no_candidate_attempts", evidence.noCandidateAttempts());
        result.put("evidence_event_ids", evidence.evidenceEventIds());
        result.put("deterministic_reason", evidence.deterministicReason().name());
        result.put("has_sufficient_evidence", evidence.hasSufficientEvidence());
        return result;
    }
}
