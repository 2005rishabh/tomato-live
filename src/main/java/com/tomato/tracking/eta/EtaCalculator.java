package com.tomato.tracking.eta;

import com.tomato.order.state.OrderStatus;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Distance-based ETA estimator using Haversine great-circle distance.
 *
 * <p>Formula: {@code ceil((distance_km / average_speed_kmh) * 60 + buffer_minutes)}.
 * This is a straight-line distance estimate, not a road-routing prediction.
 * Returns empty whenever the order is terminal, location is missing/stale, or required
 * destination coordinates are unavailable.
 */
@Component
public class EtaCalculator {

    public static final String ESTIMATE_TYPE_HAVERSINE = "haversine_distance_estimate";
    public static final String ESTIMATE_TYPE_UNAVAILABLE = "unavailable";
    private static final double EARTH_RADIUS_KM = 6371.0;

    private final double averageSpeedKmh;
    private final double prepBufferMinutes;
    private final double transitBufferMinutes;

    @Autowired
    public EtaCalculator(
            @Value("${app.tracking.average-speed-kmh:25.0}") double averageSpeedKmh,
            @Value("${app.tracking.prep-buffer-minutes:5.0}") double prepBufferMinutes,
            @Value("${app.tracking.transit-buffer-minutes:2.0}") double transitBufferMinutes
    ) {
        if (!Double.isFinite(averageSpeedKmh) || averageSpeedKmh <= 0.0) {
            throw new IllegalArgumentException("app.tracking.average-speed-kmh must be > 0");
        }
        if (!Double.isFinite(prepBufferMinutes) || prepBufferMinutes < 0.0) {
            throw new IllegalArgumentException("app.tracking.prep-buffer-minutes must be >= 0");
        }
        if (!Double.isFinite(transitBufferMinutes) || transitBufferMinutes < 0.0) {
            throw new IllegalArgumentException("app.tracking.transit-buffer-minutes must be >= 0");
        }
        this.averageSpeedKmh = averageSpeedKmh;
        this.prepBufferMinutes = prepBufferMinutes;
        this.transitBufferMinutes = transitBufferMinutes;
    }

    public Optional<Integer> estimateMinutes(
            OrderStatus status,
            boolean locationFresh,
            Double riderLat,
            Double riderLng,
            Double restaurantLat,
            Double restaurantLng,
            Double customerLat,
            Double customerLng
    ) {
        Objects.requireNonNull(status, "status must not be null");
        if (!locationFresh || riderLat == null || riderLng == null) {
            return Optional.empty();
        }
        return switch (status) {
            case ACCEPTED, READY -> {
                if (restaurantLat == null || restaurantLng == null) {
                    yield Optional.empty();
                }
                double km = haversineKm(riderLat, riderLng, restaurantLat, restaurantLng);
                yield Optional.of(toEtaMinutes(km, prepBufferMinutes));
            }
            case PICKED_UP -> {
                // Never fabricate customer destination coordinates if unavailable.
                if (customerLat == null || customerLng == null) {
                    yield Optional.empty();
                }
                double km = haversineKm(riderLat, riderLng, customerLat, customerLng);
                yield Optional.of(toEtaMinutes(km, transitBufferMinutes));
            }
            case PLACED, DELIVERED, CANCELLED -> Optional.empty();
        };
    }

    public int toEtaMinutes(double distanceKm, double bufferMinutes) {
        double rawMinutes = (distanceKm / averageSpeedKmh) * 60.0 + bufferMinutes;
        return Math.max(1, (int) Math.ceil(rawMinutes));
    }

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double radLat1 = Math.toRadians(lat1);
        double radLat2 = Math.toRadians(lat2);

        double sinHalfLat = Math.sin(dLat / 2.0);
        double sinHalfLng = Math.sin(dLng / 2.0);
        double a = sinHalfLat * sinHalfLat
                + Math.cos(radLat1) * Math.cos(radLat2) * sinHalfLng * sinHalfLng;
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(Math.max(0.0, 1.0 - a)));
        return EARTH_RADIUS_KM * c;
    }
}
