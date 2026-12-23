package com.tomato.actor.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "riders")
public class RiderEntity {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, unique = true)
    private UUID userId;

    @Column(name = "capacity", nullable = false)
    private int capacity;

    @Column(name = "active_orders", nullable = false)
    private int activeOrders;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected RiderEntity() {
    }

    public RiderEntity(UUID id, UUID userId, int capacity, int activeOrders, Instant createdAt) {
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must be >= 0");
        }
        if (activeOrders < 0 || activeOrders > capacity) {
            throw new IllegalArgumentException("activeOrders must be between 0 and capacity");
        }
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.userId = Objects.requireNonNull(userId, "userId must not be null");
        this.capacity = capacity;
        this.activeOrders = activeOrders;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getActiveOrders() {
        return activeOrders;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void incrementActiveOrders() {
        if (this.activeOrders >= this.capacity) {
            throw new IllegalStateException("Rider is already at capacity: " + this.id);
        }
        this.activeOrders++;
    }

    public void decrementActiveOrders() {
        if (this.activeOrders <= 0) {
            throw new IllegalStateException("Rider active_orders is already zero: " + this.id);
        }
        this.activeOrders--;
    }
}
