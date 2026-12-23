package com.tomato.dispatch.service;

import com.tomato.dispatch.outbox.OutboxEventEntity;
import com.tomato.dispatch.outbox.OutboxEventHandler;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Idempotent outbox handler for {@code ORDER_READY} dispatch events.
 */
@Component
public class OrderReadyDispatchHandler implements OutboxEventHandler {

    public static final String EVENT_TYPE_ORDER_READY = "ORDER_READY";

    private final DispatchService dispatchService;

    public OrderReadyDispatchHandler(DispatchService dispatchService) {
        this.dispatchService = Objects.requireNonNull(dispatchService, "dispatchService must not be null");
    }

    @Override
    public boolean supports(String eventType) {
        return EVENT_TYPE_ORDER_READY.equals(eventType);
    }

    @Override
    public void handle(OutboxEventEntity event) {
        dispatchService.dispatchOrder(event.getAggregateId());
    }
}
