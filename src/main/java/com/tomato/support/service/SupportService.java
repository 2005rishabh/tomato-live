package com.tomato.support.service;

import com.tomato.actor.entity.CustomerEntity;
import com.tomato.actor.repository.CustomerRepository;
import com.tomato.auth.jwt.JwtPrincipal;
import com.tomato.auth.service.AuthorizationService;
import com.tomato.common.exception.ApiException;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.repository.OrderRepository;
import com.tomato.support.classifier.DelayClassificationResult;
import com.tomato.support.classifier.DelayClassificationService;
import com.tomato.support.classifier.DelayEvidence;
import com.tomato.support.classifier.DelayEvidenceService;
import com.tomato.support.dto.SupportAskRequest;
import com.tomato.support.dto.SupportAskResponse;
import com.tomato.support.dto.SupportAskResponse.VerifiedFacts;
import com.tomato.support.gemini.GeminiAnswerResult;
import com.tomato.support.gemini.GeminiSupportClient;
import com.tomato.support.tools.OrderSupportTools;
import com.tomato.tracking.service.OrderTrackingService;
import com.tomato.tracking.sse.TrackingSnapshot;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Orchestrates customer-authorized AI support queries using allowlisted read-only
 * tools and Gemini function calling, with deterministic factual fallbacks whenever
 * evidence is missing or Gemini is unavailable.
 */
@Service
public class SupportService {

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final CustomerRepository customerRepository;
    private final AuthorizationService authorizationService;
    private final OrderTrackingService trackingService;
    private final DelayEvidenceService delayEvidenceService;
    private final DelayClassificationService delayClassificationService;
    private final GeminiSupportClient geminiClient;

    public SupportService(
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            CustomerRepository customerRepository,
            AuthorizationService authorizationService,
            OrderTrackingService trackingService,
            DelayEvidenceService delayEvidenceService,
            DelayClassificationService delayClassificationService,
            GeminiSupportClient geminiClient
    ) {
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository must not be null");
        this.orderEventRepository = Objects.requireNonNull(orderEventRepository, "orderEventRepository must not be null");
        this.customerRepository = Objects.requireNonNull(customerRepository, "customerRepository must not be null");
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService must not be null");
        this.trackingService = Objects.requireNonNull(trackingService, "trackingService must not be null");
        this.delayEvidenceService = Objects.requireNonNull(delayEvidenceService, "delayEvidenceService must not be null");
        this.delayClassificationService = Objects.requireNonNull(delayClassificationService, "delayClassificationService must not be null");
        this.geminiClient = Objects.requireNonNull(geminiClient, "geminiClient must not be null");
    }

    public SupportAskResponse ask(JwtPrincipal principal, SupportAskRequest request) {
        OrderEntity order = orderRepository.findById(request.orderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Order not found"));

        UUID orderCustomerUserId = customerRepository.findById(order.getCustomerId())
                .map(CustomerEntity::getUserId)
                .orElse(null);
        authorizationService.requireCustomerOwnership(principal, orderCustomerUserId);

        // Tools are bound strictly to this pre-authorized order — Gemini cannot query others.
        OrderSupportTools tools = new OrderSupportTools(
                order, orderEventRepository, trackingService, delayEvidenceService);

        TrackingSnapshot tracking = trackingService.buildSnapshot(order);
        DelayEvidence evidence = delayEvidenceService.collectEvidence(order);
        DelayClassificationResult classification = delayClassificationService.classifyFromEvidence(evidence);

        VerifiedFacts verifiedFacts = new VerifiedFacts(
                order.getStatus(),
                order.getPaymentStatus(),
                classification.reason(),
                tracking.etaMinutes(),
                tracking.locationAvailable(),
                tracking.locationStale(),
                tracking.locationAgeSeconds()
        );

        Optional<GeminiAnswerResult> aiAnswer = geminiClient.isConfigured()
                ? geminiClient.answerWithTools(request.question(), tools)
                : Optional.empty();

        if (aiAnswer.isPresent()) {
            return new SupportAskResponse(
                    aiAnswer.get().answer(), verifiedFacts, aiAnswer.get().toolsUsed(), false);
        }

        String fallbackAnswer = buildFactualFallback(request.question(), order, tracking, classification);
        return new SupportAskResponse(
                fallbackAnswer,
                verifiedFacts,
                List.of(OrderSupportTools.TOOL_GET_ORDER_DETAILS,
                        OrderSupportTools.TOOL_GET_RIDER_LOCATION,
                        OrderSupportTools.TOOL_GET_DELAY_EVIDENCE),
                true
        );
    }

    private static String buildFactualFallback(
            String question,
            OrderEntity order,
            TrackingSnapshot tracking,
            DelayClassificationResult classification
    ) {
        String lower = question == null ? "" : question.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        sb.append("Your order is currently ").append(order.getStatus())
                .append(" (payment: ").append(order.getPaymentStatus()).append(").");

        if (lower.contains("late") || lower.contains("delay") || lower.contains("why")) {
            sb.append(' ').append(classification.explanation());
        }

        if (order.getRiderId() == null) {
            sb.append(" No rider is assigned yet.");
        } else if (tracking.locationStale()) {
            sb.append(" The rider's current location is stale and unavailable.");
        } else if (!tracking.locationAvailable()) {
            sb.append(" The rider's current location is unavailable.");
        } else if (tracking.etaMinutes() != null) {
            sb.append(" Estimated time based on distance is ").append(tracking.etaMinutes()).append(" minutes.");
        }

        return sb.toString();
    }
}
