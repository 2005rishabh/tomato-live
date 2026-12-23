package com.tomato.dispatch.service;

import com.tomato.actor.entity.RiderEntity;
import com.tomato.actor.repository.RiderRepository;
import com.tomato.tracking.redis.RiderLocationRedisStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Finds the best eligible online rider near a restaurant using expanding Redis GEO radius
 * searches. Filters offline riders (expired online TTL) and riders at capacity, prefers
 * riders not previously offered this order, and falls back to previously tried eligible
 * riders only after all untried candidates are exhausted.
 *
 * <p>Never holds database row locks while calling Redis.
 */
@Service
public class RiderDiscoveryService {

    private final RiderLocationRedisStore locationRedisStore;
    private final RiderRepository riderRepository;
    private final double initialRadiusKm;
    private final double maxRadiusKm;
    private final double radiusStepKm;

    @Autowired
    public RiderDiscoveryService(
            RiderLocationRedisStore locationRedisStore,
            RiderRepository riderRepository,
            @Value("${app.dispatch.initial-radius-km:2.0}") double initialRadiusKm,
            @Value("${app.dispatch.max-radius-km:10.0}") double maxRadiusKm,
            @Value("${app.dispatch.radius-step-km:2.0}") double radiusStepKm
    ) {
        if (initialRadiusKm <= 0 || maxRadiusKm < initialRadiusKm || radiusStepKm <= 0) {
            throw new IllegalArgumentException("Invalid dispatch discovery radius limits");
        }
        this.locationRedisStore = Objects.requireNonNull(locationRedisStore, "locationRedisStore must not be null");
        this.riderRepository = Objects.requireNonNull(riderRepository, "riderRepository must not be null");
        this.initialRadiusKm = initialRadiusKm;
        this.maxRadiusKm = maxRadiusKm;
        this.radiusStepKm = radiusStepKm;
    }

    public Optional<UUID> findBestCandidate(
            double restaurantLat,
            double restaurantLng,
            Set<UUID> previouslyOfferedRiderIds
    ) {
        Objects.requireNonNull(previouslyOfferedRiderIds, "previouslyOfferedRiderIds must not be null");

        UUID fallbackTriedCandidate = null;
        double radius = initialRadiusKm;
        while (true) {
            double effectiveRadius = Math.min(radius, maxRadiusKm);
            List<UUID> onlineRiderIds = parseUuids(
                    locationRedisStore.findNearbyOnlineRiders(restaurantLat, restaurantLng, effectiveRadius));

            if (!onlineRiderIds.isEmpty()) {
                Map<UUID, RiderEntity> ridersById = loadRidersById(onlineRiderIds);
                for (UUID candidateId : onlineRiderIds) {
                    RiderEntity rider = ridersById.get(candidateId);
                    if (rider == null || rider.getActiveOrders() >= rider.getCapacity()) {
                        continue;
                    }
                    if (!previouslyOfferedRiderIds.contains(candidateId)) {
                        return Optional.of(candidateId);
                    }
                    if (fallbackTriedCandidate == null) {
                        fallbackTriedCandidate = candidateId;
                    }
                }
            }

            if (effectiveRadius >= maxRadiusKm) {
                break;
            }
            radius = effectiveRadius + radiusStepKm;
        }

        return Optional.ofNullable(fallbackTriedCandidate);
    }

    private Map<UUID, RiderEntity> loadRidersById(List<UUID> riderIds) {
        Map<UUID, RiderEntity> map = new LinkedHashMap<>();
        for (RiderEntity rider : riderRepository.findAllById(riderIds)) {
            map.put(rider.getId(), rider);
        }
        return map;
    }

    private static List<UUID> parseUuids(List<String> rawIds) {
        List<UUID> ids = new ArrayList<>(rawIds.size());
        for (String raw : rawIds) {
            try {
                ids.add(UUID.fromString(raw));
            } catch (IllegalArgumentException ignored) {
                // Skip non-UUID members if present in Redis GEO.
            }
        }
        return ids;
    }
}
