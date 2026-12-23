package com.tomato.dispatch.outbox;

import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Drains the transactional outbox using both:
 * <ul>
 *   <li>an immediate after-commit wake-up listener for low dispatch latency, and</li>
 *   <li>a 250 ms scheduled poller as a durable recovery/safety net.</li>
 * </ul>
 *
 * <p>Handlers run outside the claim transaction so database row locks are never held
 * during Redis or external calls. Delivery is at-least-once; handlers must be idempotent.
 */
@Component
@ConditionalOnProperty(name = "app.dispatch.worker.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxWorker {

    private static final Logger log = LoggerFactory.getLogger(OutboxWorker.class);

    private final OutboxService outboxService;
    private final List<OutboxEventHandler> handlers;
    private final ExecutorService wakeExecutor;
    private final AtomicBoolean wakeupQueued = new AtomicBoolean(false);

    @Autowired
    public OutboxWorker(OutboxService outboxService, List<OutboxEventHandler> handlers) {
        this(outboxService, handlers, Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "outbox-wakeup-worker");
            thread.setDaemon(true);
            return thread;
        }));
    }

    public OutboxWorker(
            OutboxService outboxService,
            List<OutboxEventHandler> handlers,
            ExecutorService wakeExecutor
    ) {
        this.outboxService = Objects.requireNonNull(outboxService, "outboxService must not be null");
        this.handlers = List.copyOf(Objects.requireNonNull(handlers, "handlers must not be null"));
        this.wakeExecutor = Objects.requireNonNull(wakeExecutor, "wakeExecutor must not be null");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOutboxEventEnqueued(OutboxEventEnqueued event) {
        if (wakeupQueued.compareAndSet(false, true)) {
            wakeExecutor.submit(() -> {
                try {
                    processAvailableBatch();
                } catch (RuntimeException ex) {
                    log.warn("Outbox after-commit wake-up failed for event {}", event.eventId(), ex);
                } finally {
                    wakeupQueued.set(false);
                }
            });
        }
    }

    @Scheduled(fixedDelayString = "${app.dispatch.poll-ms:250}")
    public void poll() {
        try {
            int recovered = outboxService.recoverExpiredLeases();
            if (recovered > 0) {
                log.info("Recovered {} expired outbox lease(s)", recovered);
            }
            processAvailableBatch();
        } catch (RuntimeException ex) {
            log.warn("Outbox poll cycle failed", ex);
        }
    }

    /**
     * Claims a batch of eligible events (committing the claim transaction immediately)
     * and dispatches each event outside any DB lock.
     */
    public int processAvailableBatch() {
        List<OutboxEventEntity> claimed = outboxService.claimBatch();
        for (OutboxEventEntity event : claimed) {
            dispatchOne(event);
        }
        return claimed.size();
    }

    private void dispatchOne(OutboxEventEntity event) {
        Optional<OutboxEventHandler> handler = handlers.stream()
                .filter(candidate -> candidate.supports(event.getEventType()))
                .findFirst();

        if (handler.isEmpty()) {
            outboxService.recordFailure(
                    event.getId(),
                    new IllegalStateException("No outbox handler registered for event type: " + event.getEventType())
            );
            return;
        }

        try {
            handler.get().handle(event);
            outboxService.markProcessed(event.getId());
        } catch (RuntimeException ex) {
            log.warn("Outbox event {} (type={}, attempt={}) failed: {}",
                    event.getId(), event.getEventType(), event.getAttempts(), ex.getMessage());
            outboxService.recordFailure(event.getId(), ex);
        }
    }

    @PreDestroy
    public void shutdown() {
        wakeExecutor.shutdown();
    }
}
