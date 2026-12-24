package com.tomato.tracking.sse;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * In-process registry of active SSE emitters keyed by order ID.
 * Automatically removes emitters on completion, timeout, disconnect, or send failure.
 */
@Component
public class OrderTrackingEmitterRegistry {

    public static final String EVENT_TRACKING_UPDATE = "tracking_update";

    private static final Logger log = LoggerFactory.getLogger(OrderTrackingEmitterRegistry.class);

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();

    public void register(UUID orderId, SseEmitter emitter) {
        emittersByOrder.computeIfAbsent(orderId, ignored -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> remove(orderId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
    }

    public void remove(UUID orderId, SseEmitter emitter) {
        emittersByOrder.computeIfPresent(orderId, (id, emitters) -> {
            emitters.remove(emitter);
            return emitters.isEmpty() ? null : emitters;
        });
    }

    public boolean hasSubscribers(UUID orderId) {
        List<SseEmitter> emitters = emittersByOrder.get(orderId);
        return emitters != null && !emitters.isEmpty();
    }

    public int subscriberCount(UUID orderId) {
        List<SseEmitter> emitters = emittersByOrder.get(orderId);
        return emitters == null ? 0 : emitters.size();
    }

    public void broadcast(UUID orderId, TrackingSnapshot snapshot) {
        List<SseEmitter> emitters = emittersByOrder.get(orderId);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : emitters) {
            if (!sendSnapshot(orderId, emitter, snapshot)) {
                remove(orderId, emitter);
            }
        }
    }

    public boolean sendSnapshot(UUID orderId, SseEmitter emitter, TrackingSnapshot snapshot) {
        try {
            emitter.send(SseEmitter.event()
                    .name(EVENT_TRACKING_UPDATE)
                    .data(snapshot, MediaType.APPLICATION_JSON));
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("SSE client disconnected for order {}: {}", orderId, ex.getMessage());
            remove(orderId, emitter);
            return false;
        }
    }
}
