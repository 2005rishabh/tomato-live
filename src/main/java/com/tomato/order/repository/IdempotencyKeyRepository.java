package com.tomato.order.repository;

import com.tomato.order.entity.IdempotencyKeyEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKeyEntity, UUID> {

    String CLAIM_SQL = """
            INSERT INTO idempotency_keys (id, customer_id, idempotency_key, request_hash, order_id, created_at)
            VALUES (:id, :customerId, :idempotencyKey, :requestHash, :orderId, :createdAt)
            ON CONFLICT (customer_id, idempotency_key) DO NOTHING
            RETURNING id
            """;

    /**
     * Atomically claims (customer_id, idempotency_key). Never use check-then-insert.
     * Returns the inserted claim ID when this transaction won the claim, or empty when
     * an existing row already holds the key.
     */
    @Query(value = CLAIM_SQL, nativeQuery = true)
    Optional<UUID> claim(
            @Param("id") UUID id,
            @Param("customerId") UUID customerId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestHash") String requestHash,
            @Param("orderId") UUID orderId,
            @Param("createdAt") Instant createdAt
    );

    Optional<IdempotencyKeyEntity> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);
}
