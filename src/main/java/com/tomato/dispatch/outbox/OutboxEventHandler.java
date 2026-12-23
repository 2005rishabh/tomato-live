package com.tomato.dispatch.outbox;

/**
 * Idempotent handler for a specific outbox {@code event_type}.
 * Delivery is at-least-once: handlers must tolerate redelivery safely.
 */
public interface OutboxEventHandler {

    boolean supports(String eventType);

    void handle(OutboxEventEntity event);
}
