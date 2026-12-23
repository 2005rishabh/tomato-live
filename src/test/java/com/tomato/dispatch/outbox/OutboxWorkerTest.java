package com.tomato.dispatch.outbox;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxWorkerTest {

    @Test
    void usesAfterCommitWakeupAnd250MsPollingSafetyNet() throws Exception {
        var wakeMethod = OutboxWorker.class.getMethod("onOutboxEventEnqueued", OutboxEventEnqueued.class);
        var listener = wakeMethod.getAnnotation(TransactionalEventListener.class);
        assertThat(listener).isNotNull();
        assertThat(listener.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);

        var pollMethod = OutboxWorker.class.getMethod("poll");
        var scheduled = pollMethod.getAnnotation(Scheduled.class);
        assertThat(scheduled).isNotNull();
        assertThat(scheduled.fixedDelayString()).isEqualTo("${app.dispatch.poll-ms:250}");
    }

    @Test
    void marksProcessedOnlyAfterSuccessfulHandlingAndRecordsFailureOnError() {
        OutboxService outboxService = mock(OutboxService.class);
        OutboxEventEntity okEvent = new OutboxEventEntity(
                UUID.randomUUID(), "ORDER_READY", UUID.randomUUID(), "{}", Instant.now());
        OutboxEventEntity badEvent = new OutboxEventEntity(
                UUID.randomUUID(), "ORDER_READY", UUID.randomUUID(), "{}", Instant.now());
        when(outboxService.claimBatch()).thenReturn(List.of(okEvent, badEvent));

        OutboxEventHandler handler = new OutboxEventHandler() {
            @Override
            public boolean supports(String eventType) {
                return "ORDER_READY".equals(eventType);
            }

            @Override
            public void handle(OutboxEventEntity event) {
                if (event.getId().equals(badEvent.getId())) {
                    throw new IllegalStateException("handler boom");
                }
            }
        };

        ExecutorService directExecutor = Executors.newSingleThreadExecutor();
        try {
            OutboxWorker worker = new OutboxWorker(outboxService, List.of(handler), directExecutor);
            assertThat(worker.processAvailableBatch()).isEqualTo(2);
        } finally {
            directExecutor.shutdownNow();
        }

        verify(outboxService).markProcessed(okEvent.getId());
        verify(outboxService, never()).markProcessed(badEvent.getId());
        verify(outboxService).recordFailure(any(UUID.class), any(IllegalStateException.class));
        inOrder(outboxService).verify(outboxService).claimBatch();
    }

    @Test
    void twoWorkersClaimAndProcessDisjointBatchesWithoutDuplicates() throws Exception {
        ConcurrentLinkedQueue<OutboxEventEntity> queue = new ConcurrentLinkedQueue<>();
        int totalEvents = 20;
        Set<UUID> expectedIds = new HashSet<>();
        for (int i = 0; i < totalEvents; i++) {
            OutboxEventEntity event = new OutboxEventEntity(
                    UUID.randomUUID(), "ORDER_READY", UUID.randomUUID(), "{\"seq\":" + i + "}", Instant.now());
            queue.add(event);
            expectedIds.add(event.getId());
        }

        OutboxService outboxService = mock(OutboxService.class);
        when(outboxService.claimBatch()).thenAnswer(inv -> {
            List<OutboxEventEntity> batch = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                OutboxEventEntity next = queue.poll();
                if (next == null) {
                    break;
                }
                batch.add(next);
            }
            return batch;
        });

        List<UUID> workerOneHandled = new CopyOnWriteArrayList<>();
        List<UUID> workerTwoHandled = new CopyOnWriteArrayList<>();

        OutboxWorker workerOne = new OutboxWorker(
                outboxService,
                List.of(recordingHandler(workerOneHandled)),
                Executors.newSingleThreadExecutor()
        );
        OutboxWorker workerTwo = new OutboxWorker(
                outboxService,
                List.of(recordingHandler(workerTwoHandled)),
                Executors.newSingleThreadExecutor()
        );

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> f1 = pool.submit(() -> {
                ready.countDown();
                start.await();
                int count = 0;
                int claimed;
                while ((claimed = workerOne.processAvailableBatch()) > 0) {
                    count += claimed;
                }
                return count;
            });
            Future<Integer> f2 = pool.submit(() -> {
                ready.countDown();
                start.await();
                int count = 0;
                int claimed;
                while ((claimed = workerTwo.processAvailableBatch()) > 0) {
                    count += claimed;
                }
                return count;
            });

            ready.await();
            start.countDown();
            assertThat(f1.get() + f2.get()).isEqualTo(totalEvents);
        } finally {
            workerOne.shutdown();
            workerTwo.shutdown();
            pool.shutdownNow();
        }

        // Batches processed by the two workers must be strictly disjoint and complete.
        Set<UUID> union = new HashSet<>(workerOneHandled);
        union.addAll(workerTwoHandled);
        assertThat(union).containsExactlyInAnyOrderElementsOf(expectedIds);
        assertThat(workerOneHandled).doesNotContainAnyElementsOf(workerTwoHandled);
    }

    @Test
    void afterCommitWakeupDispatchesAsyncWithoutBlockingCaller() throws Exception {
        OutboxService outboxService = mock(OutboxService.class);
        OutboxEventEntity event = new OutboxEventEntity(
                UUID.randomUUID(), "ORDER_READY", UUID.randomUUID(), "{}", Instant.now());
        when(outboxService.claimBatch()).thenReturn(List.of(event));

        CountDownLatch handled = new CountDownLatch(1);
        OutboxEventHandler handler = new OutboxEventHandler() {
            @Override
            public boolean supports(String eventType) {
                return "ORDER_READY".equals(eventType);
            }

            @Override
            public void handle(OutboxEventEntity e) {
                handled.countDown();
            }
        };

        OutboxWorker worker = new OutboxWorker(
                outboxService, List.of(handler), Executors.newSingleThreadExecutor());
        try {
            worker.onOutboxEventEnqueued(new OutboxEventEnqueued(event.getId(), "ORDER_READY"));
            assertThat(handled.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } finally {
            worker.shutdown();
        }
    }

    private static OutboxEventHandler recordingHandler(List<UUID> sink) {
        return new OutboxEventHandler() {
            @Override
            public boolean supports(String eventType) {
                return "ORDER_READY".equals(eventType);
            }

            @Override
            public void handle(OutboxEventEntity event) {
                sink.add(event.getId());
            }
        };
    }
}
