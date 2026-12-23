package com.tomato.dispatch.offer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "rider_offers")
public class RiderOfferEntity {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "rider_id", nullable = false)
    private UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private RiderOfferStatus status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "round_number", nullable = false)
    private int roundNumber;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    protected RiderOfferEntity() {
    }

    public RiderOfferEntity(
            UUID id,
            UUID orderId,
            UUID riderId,
            RiderOfferStatus status,
            Instant expiresAt,
            int roundNumber,
            Instant createdAt
    ) {
        if (roundNumber < 1) {
            throw new IllegalArgumentException("roundNumber must be >= 1");
        }
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.orderId = Objects.requireNonNull(orderId, "orderId must not be null");
        this.riderId = Objects.requireNonNull(riderId, "riderId must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        this.roundNumber = roundNumber;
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

    public RiderOfferStatus getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public int getRoundNumber() {
        return roundNumber;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getRespondedAt() {
        return respondedAt;
    }

    public boolean isExpiredAt(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        // Consistent boundary rule per CONTRACT.md: valid strictly when now < expires_at.
        return !now.isBefore(this.expiresAt);
    }

    public void accept(Instant now) {
        this.status = RiderOfferStatus.ACCEPTED;
        this.respondedAt = Objects.requireNonNull(now, "now must not be null");
    }

    public void expire(Instant now) {
        this.status = RiderOfferStatus.EXPIRED;
        this.respondedAt = Objects.requireNonNull(now, "now must not be null");
    }

    public void supersede(Instant now) {
        this.status = RiderOfferStatus.SUPERSEDED;
        this.respondedAt = Objects.requireNonNull(now, "now must not be null");
    }
}
