package com.tomato.dispatch.outbox;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {

    String CLAIM_BATCH_SQL = """
            WITH jobs AS (
                SELECT id
                FROM outbox_events
                WHERE (status = 'PENDING' AND available_at <= :now)
                   OR (status = 'PROCESSING' AND lease_until <= :now)
                ORDER BY available_at, created_at
                FOR UPDATE SKIP LOCKED
                LIMIT :batchSize
            )
            UPDATE outbox_events AS o
            SET status = 'PROCESSING',
                lease_until = :leaseUntil,
                attempts = o.attempts + 1
            FROM jobs
            WHERE o.id = jobs.id
            RETURNING o.*
            """;

    String RECOVER_EXPIRED_LEASES_SQL = """
            UPDATE outbox_events
            SET status = CASE WHEN attempts >= :maxAttempts THEN 'FAILED' ELSE 'PENDING' END,
                available_at = :now,
                lease_until = NULL,
                last_error = COALESCE(last_error, 'Lease expired before completion')
            WHERE status = 'PROCESSING'
              AND lease_until <= :now
            """;

    /**
     * Atomically claims eligible PENDING rows and expired PROCESSING leases using
     * {@code FOR UPDATE SKIP LOCKED}, transitions them to {@code PROCESSING}, sets
     * {@code lease_until}, increments {@code attempts}, and returns the claimed rows.
     */
    @Query(value = CLAIM_BATCH_SQL, nativeQuery = true)
    List<OutboxEventEntity> claimBatch(
            @Param("now") Instant now,
            @Param("leaseUntil") Instant leaseUntil,
            @Param("batchSize") int batchSize
    );

    /**
     * Recovers expired {@code PROCESSING} leases back to {@code PENDING}, or marks them
     * {@code FAILED} once {@code attempts >= maxAttempts}.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = RECOVER_EXPIRED_LEASES_SQL, nativeQuery = true)
    int recoverExpiredLeases(
            @Param("now") Instant now,
            @Param("maxAttempts") int maxAttempts
    );
}
