package com.tomato.dispatch.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates durable outbox enqueueing, atomic {@code FOR UPDATE SKIP LOCKED} claiming,
 * lease recovery, retry backoff, and completion transitions.
 *
 * <p>Each state-transition method uses its own short transaction so database row locks
 * are never held while handlers execute external or Redis operations.
 */
@Service
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxService {

    private static final Duration MAX_RETRY_BACKOFF = Duration.ofSeconds(60);

    private final OutboxEventRepository outboxEventRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final OutboxProperties properties;
    private final Clock clock;

    @Autowired
    public OutboxService(
            OutboxEventRepository outboxEventRepository,
            ApplicationEventPublisher eventPublisher,
            OutboxProperties properties
    ) {
        this(outboxEventRepository, eventPublisher, properties, Clock.systemUTC());
    }

    public OutboxService(
            OutboxEventRepository outboxEventRepository,
            ApplicationEventPublisher eventPublisher,
            OutboxProperties properties,
            Clock clock
    ) {
        this.outboxEventRepository = Objects.requireNonNull(outboxEventRepository, "outboxEventRepository must not be null");
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    /**
     * Enqueues a new {@code PENDING} outbox row in the caller's transaction and publishes
     * an in-process wake-up event that fires only after the transaction commits.
     */
    @Transactional
    public OutboxEventEntity enqueue(String eventType, UUID aggregateId, String payloadJson) {
        Instant now = clock.instant();
        OutboxEventEntity event = new OutboxEventEntity(
                UUID.randomUUID(), eventType, aggregateId, payloadJson, now);
        OutboxEventEntity saved = outboxEventRepository.save(event);
        eventPublisher.publishEvent(new OutboxEventEnqueued(saved.getId(), saved.getEventType()));
        return saved;
    }

    /**
     * Atomically claims up to {@code batchSize} eligible rows in a short transaction.
     */
    @Transactional
    public List<OutboxEventEntity> claimBatch(int batchSize) {
        int effectiveBatch = batchSize > 0 ? batchSize : properties.batchSize();
        Instant now = clock.instant();
        Instant leaseUntil = now.plusSeconds(properties.leaseSeconds());
        return outboxEventRepository.claimBatch(now, leaseUntil, effectiveBatch);
    }

    public List<OutboxEventEntity> claimBatch() {
        return claimBatch(properties.batchSize());
    }

    @Transactional
    public int recoverExpiredLeases() {
        return outboxEventRepository.recoverExpiredLeases(clock.instant(), properties.maxAttempts());
    }

    @Transactional
    public void markProcessed(UUID eventId) {
        OutboxEventEntity event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Outbox event not found: " + eventId));
        event.markProcessed(clock.instant());
        outboxEventRepository.save(event);
    }

    @Transactional
    public OutboxEventEntity recordFailure(UUID eventId, Throwable error) {
        OutboxEventEntity event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Outbox event not found: " + eventId));
        String errorMessage = describeError(error);
        if (event.getAttempts() >= properties.maxAttempts()) {
            event.markFailed(errorMessage);
        } else {
            Duration delay = calculateBackoff(event.getAttempts());
            event.scheduleRetry(clock.instant().plus(delay), errorMessage);
        }
        return outboxEventRepository.save(event);
    }

    Duration calculateBackoff(int attempts) {
        int exponent = Math.max(0, Math.min(attempts - 1, 20));
        long multiplier = 1L << exponent;
        long delayMs;
        try {
            delayMs = Math.multiplyExact(properties.retryBaseDelayMs(), multiplier);
        } catch (ArithmeticException ex) {
            return MAX_RETRY_BACKOFF;
        }
        return Duration.ofMillis(Math.min(delayMs, MAX_RETRY_BACKOFF.toMillis()));
    }

    private static String describeError(Throwable error) {
        if (error == null) {
            return "Unknown outbox processing error";
        }
        String message = error.getMessage();
        return (message == null || message.isBlank())
                ? error.getClass().getSimpleName()
                : error.getClass().getSimpleName() + ": " + message;
    }
}
