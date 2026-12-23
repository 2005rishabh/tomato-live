package com.tomato.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "webhook_events")
public class WebhookEventEntity {

    @Id
    private UUID id;

    @Column(name = "provider_event_id", nullable = false, length = 255)
    private String providerEventId;

    @Column(name = "event_type", nullable = false, length = 128)
    private String eventType;

    @Column(name = "processed_at", nullable = false, updatable = false)
    private Instant processedAt;

    protected WebhookEventEntity() {
    }

    public WebhookEventEntity(UUID id, String providerEventId, String eventType, Instant processedAt) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.providerEventId = Objects.requireNonNull(providerEventId, "providerEventId must not be null");
        this.eventType = Objects.requireNonNull(eventType, "eventType must not be null");
        this.processedAt = Objects.requireNonNull(processedAt, "processedAt must not be null");
    }

    public UUID getId() {
        return id;
    }

    public String getProviderEventId() {
        return providerEventId;
    }

    public String getEventType() {
        return eventType;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }
}
