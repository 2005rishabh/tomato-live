package com.tomato.payment.repository;

import com.tomato.payment.entity.WebhookEventEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookEventRepository extends JpaRepository<WebhookEventEntity, UUID> {

    String CLAIM_SQL = """
            INSERT INTO webhook_events (id, provider_event_id, event_type, processed_at)
            VALUES (:id, :providerEventId, :eventType, :processedAt)
            ON CONFLICT (provider_event_id) DO NOTHING
            RETURNING id
            """;

    /**
     * Atomically records a webhook provider event ID under {@code uq_webhook_provider_event}.
     * Returns the inserted row ID when this delivery won the claim, or empty on duplicates.
     */
    @Query(value = CLAIM_SQL, nativeQuery = true)
    Optional<UUID> claim(
            @Param("id") UUID id,
            @Param("providerEventId") String providerEventId,
            @Param("eventType") String eventType,
            @Param("processedAt") Instant processedAt
    );

    Optional<WebhookEventEntity> findByProviderEventId(String providerEventId);
}
