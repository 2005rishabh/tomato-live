package com.tomato.payment.dto;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

public record ValidatedPaymentEvent(
        String eventId,
        String eventType,
        UUID orderId,
        BigDecimal amount
) {

    public ValidatedPaymentEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(orderId, "orderId must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
    }
}
