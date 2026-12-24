package com.tomato.support.classifier;

import com.tomato.order.entity.OrderEntity;
import com.tomato.support.gemini.GeminiSupportClient;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Classifies order delays using deterministic evidence first and optional Gemini
 * classification second. Always validates model output against {@link DelayReason}
 * and the real supplied evidence IDs, and returns {@link DelayReason#UNKNOWN} when
 * evidence is insufficient.
 */
@Service
public class DelayClassificationService {

    private final DelayEvidenceService evidenceService;
    private final OrderDelayAssessmentRepository assessmentRepository;
    private final GeminiSupportClient geminiClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public DelayClassificationService(
            DelayEvidenceService evidenceService,
            OrderDelayAssessmentRepository assessmentRepository,
            GeminiSupportClient geminiClient,
            ObjectMapper objectMapper
    ) {
        this(evidenceService, assessmentRepository, geminiClient, objectMapper, Clock.systemUTC());
    }

    public DelayClassificationService(
            DelayEvidenceService evidenceService,
            OrderDelayAssessmentRepository assessmentRepository,
            GeminiSupportClient geminiClient,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.evidenceService = Objects.requireNonNull(evidenceService, "evidenceService must not be null");
        this.assessmentRepository = Objects.requireNonNull(assessmentRepository, "assessmentRepository must not be null");
        this.geminiClient = Objects.requireNonNull(geminiClient, "geminiClient must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Transactional
    public DelayClassificationResult classifyAndPersist(OrderEntity order) {
        DelayEvidence evidence = evidenceService.collectEvidence(order);
        DelayClassificationResult result = classifyFromEvidence(evidence);

        String evidenceJson = objectMapper.writeValueAsString(evidence);
        assessmentRepository.save(new OrderDelayAssessmentEntity(
                UUID.randomUUID(), order.getId(), result.reason(), evidenceJson, clock.instant()));
        return result;
    }

    public DelayClassificationResult classifyFromEvidence(DelayEvidence evidence) {
        if (!evidence.hasSufficientEvidence()
                && evidence.deterministicReason() == DelayReason.UNKNOWN) {
            return new DelayClassificationResult(
                    DelayReason.UNKNOWN,
                    "There is not enough verified timeline or dispatch evidence to confirm a delay cause.",
                    evidence.evidenceEventIds(),
                    false
            );
        }

        if (geminiClient.isConfigured()) {
            Optional<DelayClassificationResult> aiResult = tryGeminiClassification(evidence);
            if (aiResult.isPresent()) {
                return aiResult.get();
            }
        }

        return new DelayClassificationResult(
                evidence.deterministicReason(),
                deterministicExplanation(evidence),
                evidence.evidenceEventIds(),
                false
        );
    }

    private Optional<DelayClassificationResult> tryGeminiClassification(DelayEvidence evidence) {
        try {
            String evidenceJson = objectMapper.writeValueAsString(evidence);
            Optional<String> raw = geminiClient.classifyDelay(evidenceJson);
            if (raw.isEmpty() || raw.get().isBlank()) {
                return Optional.empty();
            }
            JsonNode node = objectMapper.readTree(raw.get());
            if (node == null || !node.isObject()) {
                return Optional.empty();
            }
            JsonNode reasonNode = node.get("reason");
            if (reasonNode == null || !reasonNode.isString()) {
                return Optional.empty();
            }
            DelayReason parsedReason = parseDelayReason(reasonNode.asString());
            if (parsedReason == null) {
                return Optional.empty();
            }

            Set<String> allowedIds = new HashSet<>(evidence.evidenceEventIds());
            List<String> validIds = new java.util.ArrayList<>();
            JsonNode idsNode = node.get("evidence_event_ids");
            if (idsNode != null && idsNode.isArray()) {
                for (JsonNode idNode : idsNode) {
                    if (idNode.isString() && allowedIds.contains(idNode.asString())) {
                        validIds.add(idNode.asString());
                    }
                }
            }
            if (validIds.isEmpty()) {
                validIds = evidence.evidenceEventIds();
            }

            String explanation = node.has("explanation") && node.get("explanation").isString()
                    && !node.get("explanation").asString().isBlank()
                    ? node.get("explanation").asString()
                    : deterministicExplanation(evidence);

            return Optional.of(new DelayClassificationResult(parsedReason, explanation, List.copyOf(validIds), true));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static DelayReason parseDelayReason(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return DelayReason.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String deterministicExplanation(DelayEvidence evidence) {
        return switch (evidence.deterministicReason()) {
            case PAYMENT_PENDING -> "Payment has not been confirmed yet.";
            case RESTAURANT_PREP_DELAY -> "Restaurant preparation took " + evidence.prepMinutes()
                    + " minutes against a " + evidence.prepSlaMinutes() + "-minute target.";
            case NO_RIDER_AVAILABLE -> "No eligible rider was available within the dispatch window.";
            case RIDER_TRANSIT_DELAY -> "Transit took " + evidence.transitMinutes()
                    + " minutes against a " + evidence.transitSlaMinutes() + "-minute target.";
            case ON_TIME -> "All measured order milestones are within SLA targets.";
            case UNKNOWN -> "There is not enough verified evidence to confirm the cause of any delay.";
        };
    }
}
