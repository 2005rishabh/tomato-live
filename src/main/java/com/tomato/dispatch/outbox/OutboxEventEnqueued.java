package com.tomato.dispatch.outbox;

import java.util.UUID;

/**
 * In-process after-commit wake-up signal published when an outbox event is written.
 * The durable queue is always PostgreSQL {@code outbox_events}; the 250 ms poller
 * guarantees delivery even if this signal is missed or the process restarts.
 */
public record OutboxEventEnqueued(UUID eventId, String eventType) {
}
