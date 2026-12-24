package com.tomato.support.classifier;

/**
 * Allowed delay classification reasons matching the PostgreSQL CHECK constraint
 * {@code ck_order_delay_assessments_reason}.
 */
public enum DelayReason {
    RESTAURANT_PREP_DELAY,
    NO_RIDER_AVAILABLE,
    RIDER_TRANSIT_DELAY,
    PAYMENT_PENDING,
    ON_TIME,
    UNKNOWN
}
