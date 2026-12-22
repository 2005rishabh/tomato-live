package com.tomato.tracking.redis;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class RiderLocationRedisStore {

    public static final String RIDERS_GEO_KEY = "riders:geo";
    public static final String RIDER_LOCATION_KEY_PREFIX = "rider:loc:";
    public static final String RIDER_ONLINE_KEY_PREFIX = "rider:online:";

    private final StringRedisTemplate redisTemplate;
    private final Duration onlineTtl;

    public RiderLocationRedisStore(
            StringRedisTemplate redisTemplate,
            @Value("${app.rider.location-ttl-seconds:60}") long onlineTtlSeconds
    ) {
        if (onlineTtlSeconds <= 0) {
            throw new IllegalArgumentException("app.rider.location-ttl-seconds must be > 0");
        }
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.onlineTtl = Duration.ofSeconds(onlineTtlSeconds);
    }

    public void recordLocation(String riderId, double latitude, double longitude, Instant updatedAt) {
        if (riderId == null || riderId.isBlank()) {
            throw new IllegalArgumentException("riderId must not be blank");
        }
        if (!Double.isFinite(latitude) || latitude < -90.0 || latitude > 90.0) {
            throw new IllegalArgumentException("latitude must be between -90 and 90");
        }
        if (!Double.isFinite(longitude) || longitude < -180.0 || longitude > 180.0) {
            throw new IllegalArgumentException("longitude must be between -180 and 180");
        }
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");

        // Redis GEO expects Point(longitude, latitude).
        redisTemplate.opsForGeo().add(RIDERS_GEO_KEY, new Point(longitude, latitude), riderId);
        redisTemplate.opsForHash().putAll(
                locationKey(riderId),
                Map.of(
                        "lat", Double.toString(latitude),
                        "lng", Double.toString(longitude),
                        "updated_at", updatedAt.toString()
                )
        );
        redisTemplate.opsForValue().set(onlineKey(riderId), "1", onlineTtl);
    }

    public boolean isOnline(String riderId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(onlineKey(riderId)));
    }

    public Optional<RiderLocationSnapshot> getLatestLocation(String riderId) {
        Map<Object, Object> entries = redisTemplate.opsForHash().entries(locationKey(riderId));
        if (entries == null || entries.isEmpty()) {
            return Optional.empty();
        }
        Object lat = entries.get("lat");
        Object lng = entries.get("lng");
        Object updatedAt = entries.get("updated_at");
        if (lat == null || lng == null || updatedAt == null) {
            return Optional.empty();
        }
        return Optional.of(new RiderLocationSnapshot(
                Double.parseDouble(lat.toString()),
                Double.parseDouble(lng.toString()),
                Instant.parse(updatedAt.toString())
        ));
    }

    public Duration getOnlineTtl() {
        return onlineTtl;
    }

    public static String locationKey(String riderId) {
        return RIDER_LOCATION_KEY_PREFIX + riderId;
    }

    public static String onlineKey(String riderId) {
        return RIDER_ONLINE_KEY_PREFIX + riderId;
    }

    public record RiderLocationSnapshot(double latitude, double longitude, Instant updatedAt) {
    }
}
