package com.tomato.dispatch.outbox;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
        "spring.ai.model.chat=none",
        "app.eval.enabled=false",
        "app.dispatch.worker.enabled=false",
        "app.jwt.secret=outbox-it-jwt-secret-at-least-32-bytes-long",
        "app.payment.webhook-secret=outbox-it-webhook-secret"
})
class OutboxRepositoryPostgresIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void twoWorkersClaimDisjointBatchesWithForUpdateSkipLockedAndRecoverExpiredLeases() throws Exception {
        Instant now = Instant.now();
        Set<UUID> insertedIds = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            OutboxEventEntity row = outboxEventRepository.save(new OutboxEventEntity(
                    UUID.randomUUID(), "ORDER_READY", UUID.randomUUID(), "{\"seq\":" + i + "}", now));
            insertedIds.add(row.getId());
        }

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<OutboxEventEntity> batchOne;
        List<OutboxEventEntity> batchTwo;
        try {
            Future<List<OutboxEventEntity>> f1 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return outboxService.claimBatch(5);
            });
            Future<List<OutboxEventEntity>> f2 = pool.submit(() -> {
                ready.countDown();
                start.await();
                return outboxService.claimBatch(5);
            });
            ready.await();
            start.countDown();
            batchOne = f1.get();
            batchTwo = f2.get();
        } finally {
            pool.shutdownNow();
        }

        Set<UUID> idsOne = new HashSet<>(batchOne.stream().map(OutboxEventEntity::getId).toList());
        Set<UUID> idsTwo = new HashSet<>(batchTwo.stream().map(OutboxEventEntity::getId).toList());

        assertThat(idsOne).doesNotContainAnyElementsOf(idsTwo);
        Set<UUID> combined = new HashSet<>(idsOne);
        combined.addAll(idsTwo);
        assertThat(combined).containsExactlyInAnyOrderElementsOf(insertedIds);

        for (OutboxEventEntity event : batchOne) {
            assertThat(event.getStatus()).isEqualTo(OutboxStatus.PROCESSING);
            assertThat(event.getAttempts()).isEqualTo(1);
            assertThat(event.getLeaseUntil()).isNotNull();
        }

        // Expire one lease manually and verify recovery resets it to PENDING.
        UUID expiredId = batchOne.get(0).getId();
        jdbcTemplate.update(
                "UPDATE outbox_events SET lease_until = now() - interval '5 seconds' WHERE id = ?",
                expiredId
        );
        int recovered = outboxService.recoverExpiredLeases();
        assertThat(recovered).isEqualTo(1);

        OutboxEventEntity recoveredRow = outboxEventRepository.findById(expiredId).orElseThrow();
        assertThat(recoveredRow.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(recoveredRow.getLeaseUntil()).isNull();
        assertThat(recoveredRow.getLastError()).isNotBlank();
    }
}
