package com.tomato.dispatch.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-23T15:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private OutboxEventRepository repository;
    private ApplicationEventPublisher publisher;
    private OutboxProperties properties;
    private OutboxService service;

    @BeforeEach
    void setUp() {
        repository = mock(OutboxEventRepository.class);
        publisher = mock(ApplicationEventPublisher.class);
        properties = new OutboxProperties(250L, 10, 30L, 3, 500L);
        service = new OutboxService(repository, publisher, properties, FIXED_CLOCK);

        when(repository.save(any(OutboxEventEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void enqueuesPendingEventAndPublishesAfterCommitWakeupSignal() {
        UUID aggregateId = UUID.randomUUID();

        OutboxEventEntity saved = service.enqueue("ORDER_READY", aggregateId, "{\"order_id\":\"1\"}");

        assertThat(saved.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(saved.getAttempts()).isZero();
        assertThat(saved.getAvailableAt()).isEqualTo(NOW);
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
        assertThat(saved.getLeaseUntil()).isNull();

        ArgumentCaptor<OutboxEventEnqueued> eventCaptor = ArgumentCaptor.forClass(OutboxEventEnqueued.class);
        verify(publisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue().eventId()).isEqualTo(saved.getId());
        assertThat(eventCaptor.getValue().eventType()).isEqualTo("ORDER_READY");
    }

    @Test
    void claimsBatchWithLeaseWindowAndRecoversExpiredLeases() {
        when(repository.claimBatch(NOW, NOW.plusSeconds(30), 10)).thenReturn(List.of());
        when(repository.recoverExpiredLeases(NOW, 3)).thenReturn(2);

        service.claimBatch();
        int recovered = service.recoverExpiredLeases();

        verify(repository).claimBatch(NOW, NOW.plusSeconds(30), 10);
        assertThat(recovered).isEqualTo(2);
        verify(repository).recoverExpiredLeases(NOW, 3);
    }

    @Test
    void marksProcessedAndClearsLeaseAndErrorMetadata() {
        UUID eventId = UUID.randomUUID();
        OutboxEventEntity event = new OutboxEventEntity(eventId, "ORDER_READY", UUID.randomUUID(), "{}", NOW);
        event.scheduleRetry(NOW.plusSeconds(5), "temporary redis timeout");
        when(repository.findById(eventId)).thenReturn(Optional.of(event));

        service.markProcessed(eventId);

        assertThat(event.getStatus()).isEqualTo(OutboxStatus.PROCESSED);
        assertThat(event.getLeaseUntil()).isNull();
        assertThat(event.getLastError()).isNull();
        assertThat(event.getProcessedAt()).isEqualTo(NOW);
        verify(repository).save(event);
    }

    @Test
    void schedulesExponentialBackoffRetryAndMarksFailedAtMaxAttempts() throws Exception {
        UUID eventId = UUID.randomUUID();
        OutboxEventEntity event = new OutboxEventEntity(eventId, "ORDER_READY", UUID.randomUUID(), "{}", NOW);
        setAttempts(event, 2);
        when(repository.findById(eventId)).thenReturn(Optional.of(event));

        OutboxEventEntity retried = service.recordFailure(eventId, new IllegalStateException("redis down"));

        assertThat(retried.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(retried.getLeaseUntil()).isNull();
        assertThat(retried.getAvailableAt()).isEqualTo(NOW.plusMillis(1000L));
        assertThat(retried.getLastError()).contains("redis down");

        setAttempts(event, 3);
        OutboxEventEntity failed = service.recordFailure(eventId, new IllegalStateException("still down"));

        assertThat(failed.getStatus()).isEqualTo(OutboxStatus.FAILED);
        assertThat(failed.getLeaseUntil()).isNull();
        assertThat(failed.getLastError()).contains("still down");

        assertThat(service.calculateBackoff(1)).isEqualTo(Duration.ofMillis(500));
        assertThat(service.calculateBackoff(2)).isEqualTo(Duration.ofMillis(1000));
        assertThat(service.calculateBackoff(100)).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void claimAndRecoveryQueriesUseForUpdateSkipLockedAndAtomicUpdateReturning() {
        assertThat(OutboxEventRepository.CLAIM_BATCH_SQL)
                .contains("FOR UPDATE SKIP LOCKED")
                .contains("UPDATE outbox_events")
                .contains("status = 'PROCESSING'")
                .contains("attempts = o.attempts + 1")
                .contains("lease_until = :leaseUntil")
                .contains("RETURNING o.*");

        assertThat(OutboxEventRepository.RECOVER_EXPIRED_LEASES_SQL)
                .contains("status = 'PROCESSING'")
                .contains("lease_until <= :now")
                .contains("'FAILED'")
                .contains("'PENDING'");
    }

    private static void setAttempts(OutboxEventEntity entity, int attempts) throws Exception {
        var field = OutboxEventEntity.class.getDeclaredField("attempts");
        field.setAccessible(true);
        field.setInt(entity, attempts);
    }
}
