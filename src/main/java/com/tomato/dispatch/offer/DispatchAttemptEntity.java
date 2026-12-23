package com.tomato.dispatch.offer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "dispatch_attempts")
public class DispatchAttemptEntity {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "rider_id")
    private UUID riderId;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Column(name = "result", nullable = false, length = 64)
    private String result;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected DispatchAttemptEntity() {
    }

    public DispatchAttemptEntity(
            UUID id,
            UUID orderId,
            UUID riderId,
            int attemptNumber,
            String result,
            Instant createdAt
    ) {
        if (attemptNumber < 1) {
            throw new IllegalArgumentException("attemptNumber must be >= 1");
        }
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.orderId = Objects.requireNonNull(orderId, "orderId must not be null");
        this.riderId = riderId;
        this.attemptNumber = attemptNumber;
        this.result = Objects.requireNonNull(result, "result must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getRiderId() {
        return riderId;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public String getResult() {
        return result;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
