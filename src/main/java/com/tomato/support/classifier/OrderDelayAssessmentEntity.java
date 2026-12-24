package com.tomato.support.classifier;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "order_delay_assessments")
public class OrderDelayAssessmentEntity {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason", nullable = false, length = 64)
    private DelayReason reason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", nullable = false, columnDefinition = "jsonb")
    private String evidence;

    @Column(name = "classified_at", nullable = false, updatable = false)
    private Instant classifiedAt;

    protected OrderDelayAssessmentEntity() {
    }

    public OrderDelayAssessmentEntity(
            UUID id,
            UUID orderId,
            DelayReason reason,
            String evidence,
            Instant classifiedAt
    ) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.orderId = Objects.requireNonNull(orderId, "orderId must not be null");
        this.reason = Objects.requireNonNull(reason, "reason must not be null");
        this.evidence = Objects.requireNonNull(evidence, "evidence must not be null");
        this.classifiedAt = Objects.requireNonNull(classifiedAt, "classifiedAt must not be null");
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public DelayReason getReason() {
        return reason;
    }

    public String getEvidence() {
        return evidence;
    }

    public Instant getClassifiedAt() {
        return classifiedAt;
    }
}
