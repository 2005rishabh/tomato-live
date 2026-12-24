package com.tomato.support.classifier;

import com.tomato.dispatch.offer.DispatchAttemptEntity;
import com.tomato.dispatch.offer.DispatchAttemptRepository;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.entity.OrderEventEntity;
import com.tomato.order.repository.OrderEventRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Deterministically gathers verified delay evidence from PostgreSQL orders,
 * order events, and dispatch attempts, and computes the fallback {@link DelayReason}.
 */
@Service
public class DelayEvidenceService {

    private final OrderEventRepository orderEventRepository;
    private final DispatchAttemptRepository dispatchAttemptRepository;
    private final long prepSlaMinutes;
    private final long riderWaitSlaMinutes;
    private final long transitSlaMinutes;
    private final Clock clock;

    @Autowired
    public DelayEvidenceService(
            OrderEventRepository orderEventRepository,
            DispatchAttemptRepository dispatchAttemptRepository,
            @Value("${app.sla.prep-minutes:10}") long prepSlaMinutes,
            @Value("${app.sla.rider-wait-minutes:5}") long riderWaitSlaMinutes,
            @Value("${app.sla.transit-minutes:20}") long transitSlaMinutes
    ) {
        this(orderEventRepository, dispatchAttemptRepository,
                prepSlaMinutes, riderWaitSlaMinutes, transitSlaMinutes, Clock.systemUTC());
    }

    public DelayEvidenceService(
            OrderEventRepository orderEventRepository,
            DispatchAttemptRepository dispatchAttemptRepository,
            long prepSlaMinutes,
            long riderWaitSlaMinutes,
            long transitSlaMinutes,
            Clock clock
    ) {
        this.orderEventRepository = Objects.requireNonNull(orderEventRepository, "orderEventRepository must not be null");
        this.dispatchAttemptRepository = Objects.requireNonNull(dispatchAttemptRepository, "dispatchAttemptRepository must not be null");
        this.prepSlaMinutes = prepSlaMinutes;
        this.riderWaitSlaMinutes = riderWaitSlaMinutes;
        this.transitSlaMinutes = transitSlaMinutes;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public DelayEvidence collectEvidence(OrderEntity order) {
        Objects.requireNonNull(order, "order must not be null");
        Instant now = clock.instant();

        List<OrderEventEntity> events = orderEventRepository.findByOrderIdOrderByCreatedAtAsc(order.getId());
        List<DispatchAttemptEntity> attempts = dispatchAttemptRepository.findByOrderIdOrderByAttemptNumberAsc(order.getId());

        Map<OrderStatus, Instant> firstSeen = new EnumMap<>(OrderStatus.class);
        List<String> evidenceIds = new ArrayList<>();
        for (OrderEventEntity event : events) {
            firstSeen.putIfAbsent(event.getToStatus(), event.getCreatedAt());
            evidenceIds.add(event.getId().toString());
        }

        int noCandidateAttempts = 0;
        for (DispatchAttemptEntity attempt : attempts) {
            evidenceIds.add(attempt.getId().toString());
            if ("NO_CANDIDATE".equals(attempt.getResult())) {
                noCandidateAttempts++;
            }
        }

        Long prepMinutes = durationMinutes(firstSeen.get(OrderStatus.ACCEPTED), firstSeen.get(OrderStatus.READY));
        Long riderWaitMinutes = computeRiderWaitMinutes(order, firstSeen, now);
        Long transitMinutes = computeTransitMinutes(order, firstSeen, now);

        boolean hasMeasurements = prepMinutes != null
                || riderWaitMinutes != null
                || transitMinutes != null
                || noCandidateAttempts > 0
                || order.getPaymentStatus() != PaymentStatus.PAID;
        boolean hasSufficientEvidence = !events.isEmpty() && hasMeasurements;

        DelayReason reason = classifyDeterministically(
                order, hasSufficientEvidence, prepMinutes, riderWaitMinutes, transitMinutes, noCandidateAttempts);

        return new DelayEvidence(
                order.getId().toString(),
                order.getStatus(),
                order.getPaymentStatus(),
                order.getRiderId() != null,
                prepMinutes,
                prepSlaMinutes,
                riderWaitMinutes,
                riderWaitSlaMinutes,
                transitMinutes,
                transitSlaMinutes,
                attempts.size(),
                noCandidateAttempts,
                List.copyOf(evidenceIds),
                hasSufficientEvidence,
                reason
        );
    }

    private DelayReason classifyDeterministically(
            OrderEntity order,
            boolean hasSufficientEvidence,
            Long prepMinutes,
            Long riderWaitMinutes,
            Long transitMinutes,
            int noCandidateAttempts
    ) {
        if (order.getPaymentStatus() != PaymentStatus.PAID && order.getStatus() == OrderStatus.PLACED) {
            return DelayReason.PAYMENT_PENDING;
        }
        if (!hasSufficientEvidence) {
            return DelayReason.UNKNOWN;
        }
        if (prepMinutes != null && prepMinutes > prepSlaMinutes) {
            return DelayReason.RESTAURANT_PREP_DELAY;
        }
        if (noCandidateAttempts > 0
                || (order.getRiderId() == null && riderWaitMinutes != null && riderWaitMinutes > riderWaitSlaMinutes)) {
            return DelayReason.NO_RIDER_AVAILABLE;
        }
        if (transitMinutes != null && transitMinutes > transitSlaMinutes) {
            return DelayReason.RIDER_TRANSIT_DELAY;
        }
        if (prepMinutes != null || riderWaitMinutes != null || transitMinutes != null) {
            return DelayReason.ON_TIME;
        }
        return DelayReason.UNKNOWN;
    }

    private static Long computeRiderWaitMinutes(
            OrderEntity order,
            Map<OrderStatus, Instant> firstSeen,
            Instant now
    ) {
        Instant readyAt = firstSeen.get(OrderStatus.READY);
        if (readyAt == null) {
            return null;
        }
        Instant pickedUpAt = firstSeen.get(OrderStatus.PICKED_UP);
        if (pickedUpAt != null) {
            return durationMinutes(readyAt, pickedUpAt);
        }
        if (order.getStatus() == OrderStatus.READY) {
            return durationMinutes(readyAt, now);
        }
        return null;
    }

    private static Long computeTransitMinutes(
            OrderEntity order,
            Map<OrderStatus, Instant> firstSeen,
            Instant now
    ) {
        Instant pickedUpAt = firstSeen.get(OrderStatus.PICKED_UP);
        if (pickedUpAt == null) {
            return null;
        }
        Instant deliveredAt = firstSeen.get(OrderStatus.DELIVERED);
        if (deliveredAt != null) {
            return durationMinutes(pickedUpAt, deliveredAt);
        }
        if (order.getStatus() == OrderStatus.PICKED_UP) {
            return durationMinutes(pickedUpAt, now);
        }
        return null;
    }

    private static Long durationMinutes(Instant start, Instant end) {
        if (start == null || end == null) {
            return null;
        }
        return Math.max(0L, Duration.between(start, end).toMinutes());
    }
}
