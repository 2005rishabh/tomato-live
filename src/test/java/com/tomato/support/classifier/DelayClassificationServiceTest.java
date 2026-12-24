package com.tomato.support.classifier;

import com.tomato.dispatch.offer.DispatchAttemptEntity;
import com.tomato.dispatch.offer.DispatchAttemptRepository;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.support.gemini.GeminiSupportClient;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DelayClassificationServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-24T05:00:00Z");

    private OrderEventRepository eventRepository;
    private DispatchAttemptRepository attemptRepository;
    private OrderDelayAssessmentRepository assessmentRepository;
    private GeminiSupportClient geminiClient;
    private DelayEvidenceService evidenceService;
    private DelayClassificationService classificationService;

    @BeforeEach
    void setUp() {
        eventRepository = mock(OrderEventRepository.class);
        attemptRepository = mock(DispatchAttemptRepository.class);
        assessmentRepository = mock(OrderDelayAssessmentRepository.class);
        geminiClient = mock(GeminiSupportClient.class);
        when(geminiClient.isConfigured()).thenReturn(false);
        when(assessmentRepository.save(any(OrderDelayAssessmentEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(attemptRepository.findByOrderIdOrderByAttemptNumberAsc(any())).thenReturn(List.of());

        evidenceService = new DelayEvidenceService(
                eventRepository, attemptRepository, 10, 5, 20, Clock.fixed(T0.plusSeconds(3600), ZoneOffset.UTC));
        classificationService = new DelayClassificationService(
                evidenceService, assessmentRepository, geminiClient, new ObjectMapper(),
                Clock.fixed(T0.plusSeconds(3600), ZoneOffset.UTC));
    }

    @Test
    void classifiesAllSixReasonsDeterministically() {
        // 1. PAYMENT_PENDING
        OrderEntity unpaid = order(OrderStatus.PLACED, PaymentStatus.PENDING);
        when(eventRepository.findByOrderIdOrderByCreatedAtAsc(unpaid.getId()))
                .thenReturn(List.of(event(unpaid.getId(), null, OrderStatus.PLACED, T0)));
        assertThat(classificationService.classifyAndPersist(unpaid).reason()).isEqualTo(DelayReason.PAYMENT_PENDING);

        // 2. RESTAURANT_PREP_DELAY (18 min > 10 min SLA)
        OrderEntity prepDelay = order(OrderStatus.READY, PaymentStatus.PAID);
        when(eventRepository.findByOrderIdOrderByCreatedAtAsc(prepDelay.getId())).thenReturn(List.of(
                event(prepDelay.getId(), OrderStatus.PLACED, OrderStatus.ACCEPTED, T0),
                event(prepDelay.getId(), OrderStatus.ACCEPTED, OrderStatus.READY, T0.plusSeconds(18 * 60))
        ));
        assertThat(classificationService.classifyAndPersist(prepDelay).reason())
                .isEqualTo(DelayReason.RESTAURANT_PREP_DELAY);

        // 3. NO_RIDER_AVAILABLE
        OrderEntity noRider = order(OrderStatus.READY, PaymentStatus.PAID);
        when(eventRepository.findByOrderIdOrderByCreatedAtAsc(noRider.getId())).thenReturn(List.of(
                event(noRider.getId(), OrderStatus.PLACED, OrderStatus.ACCEPTED, T0),
                event(noRider.getId(), OrderStatus.ACCEPTED, OrderStatus.READY, T0.plusSeconds(5 * 60))
        ));
        when(attemptRepository.findByOrderIdOrderByAttemptNumberAsc(noRider.getId())).thenReturn(List.of(
                new DispatchAttemptEntity(UUID.randomUUID(), noRider.getId(), null, 1, "NO_CANDIDATE", T0.plusSeconds(310))
        ));
        assertThat(classificationService.classifyAndPersist(noRider).reason())
                .isEqualTo(DelayReason.NO_RIDER_AVAILABLE);

        // 4. RIDER_TRANSIT_DELAY (30 min > 20 min SLA)
        OrderEntity transitDelay = order(OrderStatus.DELIVERED, PaymentStatus.PAID);
        transitDelay.assignRider(UUID.randomUUID(), T0.plusSeconds(6 * 60));
        when(eventRepository.findByOrderIdOrderByCreatedAtAsc(transitDelay.getId())).thenReturn(List.of(
                event(transitDelay.getId(), OrderStatus.PLACED, OrderStatus.ACCEPTED, T0),
                event(transitDelay.getId(), OrderStatus.ACCEPTED, OrderStatus.READY, T0.plusSeconds(5 * 60)),
                event(transitDelay.getId(), OrderStatus.READY, OrderStatus.PICKED_UP, T0.plusSeconds(7 * 60)),
                event(transitDelay.getId(), OrderStatus.PICKED_UP, OrderStatus.DELIVERED, T0.plusSeconds(37 * 60))
        ));
        assertThat(classificationService.classifyAndPersist(transitDelay).reason())
                .isEqualTo(DelayReason.RIDER_TRANSIT_DELAY);

        // 5. ON_TIME
        OrderEntity onTime = order(OrderStatus.DELIVERED, PaymentStatus.PAID);
        onTime.assignRider(UUID.randomUUID(), T0.plusSeconds(6 * 60));
        when(eventRepository.findByOrderIdOrderByCreatedAtAsc(onTime.getId())).thenReturn(List.of(
                event(onTime.getId(), OrderStatus.PLACED, OrderStatus.ACCEPTED, T0),
                event(onTime.getId(), OrderStatus.ACCEPTED, OrderStatus.READY, T0.plusSeconds(5 * 60)),
                event(onTime.getId(), OrderStatus.READY, OrderStatus.PICKED_UP, T0.plusSeconds(7 * 60)),
                event(onTime.getId(), OrderStatus.PICKED_UP, OrderStatus.DELIVERED, T0.plusSeconds(19 * 60))
        ));
        assertThat(classificationService.classifyAndPersist(onTime).reason()).isEqualTo(DelayReason.ON_TIME);

        // 6. UNKNOWN (insufficient evidence)
        OrderEntity insufficient = order(OrderStatus.CANCELLED, PaymentStatus.PAID);
        when(eventRepository.findByOrderIdOrderByCreatedAtAsc(insufficient.getId())).thenReturn(List.of());
        assertThat(classificationService.classifyAndPersist(insufficient).reason()).isEqualTo(DelayReason.UNKNOWN);
    }

    @Test
    void validatesGeminiEnumAndFiltersHallucinatedEvidenceIds() {
        OrderEntity prepDelay = order(OrderStatus.READY, PaymentStatus.PAID);
        OrderEventEntity acceptedEvt = event(prepDelay.getId(), OrderStatus.PLACED, OrderStatus.ACCEPTED, T0);
        OrderEventEntity readyEvt = event(prepDelay.getId(), OrderStatus.ACCEPTED, OrderStatus.READY, T0.plusSeconds(18 * 60));
        when(eventRepository.findByOrderIdOrderByCreatedAtAsc(prepDelay.getId()))
                .thenReturn(List.of(acceptedEvt, readyEvt));

        when(geminiClient.isConfigured()).thenReturn(true);
        // Hallucinated event ID must be filtered out; valid enum & real IDs accepted.
        when(geminiClient.classifyDelay(any())).thenReturn(Optional.of("""
                {"reason":"RESTAURANT_PREP_DELAY","explanation":"Prep took 18 min.","evidence_event_ids":["%s","FAKE-ID"]}
                """.formatted(readyEvt.getId())));

        DelayClassificationResult validAi = classificationService.classifyAndPersist(prepDelay);
        assertThat(validAi.aiAssisted()).isTrue();
        assertThat(validAi.reason()).isEqualTo(DelayReason.RESTAURANT_PREP_DELAY);
        assertThat(validAi.evidenceEventIds()).containsExactly(readyEvt.getId().toString());

        // Invalid enum from Gemini must fall back to deterministic classifier.
        when(geminiClient.classifyDelay(any())).thenReturn(Optional.of("""
                {"reason":"ALIEN_INVASION","explanation":"Not real."}
                """));
        DelayClassificationResult fallback = classificationService.classifyAndPersist(prepDelay);
        assertThat(fallback.aiAssisted()).isFalse();
        assertThat(fallback.reason()).isEqualTo(DelayReason.RESTAURANT_PREP_DELAY);

        ArgumentCaptor<OrderDelayAssessmentEntity> saved = ArgumentCaptor.forClass(OrderDelayAssessmentEntity.class);
        verify(assessmentRepository, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getAllValues().get(0).getReason()).isEqualTo(DelayReason.RESTAURANT_PREP_DELAY);
    }

    private static OrderEntity order(OrderStatus status, PaymentStatus paymentStatus) {
        return new OrderEntity(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), status, paymentStatus,
                new BigDecimal("300.00"), new BigDecimal("50.00"), new BigDecimal("350.00"), T0);
    }

    private static OrderEventEntity event(UUID orderId, OrderStatus from, OrderStatus to, Instant at) {
        return new OrderEventEntity(UUID.randomUUID(), orderId, from, to, UUID.randomUUID(), at);
    }
}
