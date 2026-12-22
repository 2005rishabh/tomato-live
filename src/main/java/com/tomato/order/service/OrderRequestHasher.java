package com.tomato.order.service;

import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/**
 * Produces a deterministic SHA-256 hex digest of a {@link CreateOrderRequest}.
 * Merges duplicate item lines and sorts by normalized item ID so equivalent payloads hash identically.
 */
@Component
public class OrderRequestHasher {

    public String hash(CreateOrderRequest request) {
        Map<String, Integer> aggregated = new TreeMap<>(Comparator.naturalOrder());
        for (CreateOrderItemRequest item : request.items()) {
            String normalizedId = MenuPricingService.normalizeItemId(item.itemId());
            aggregated.merge(normalizedId, item.quantity(), Integer::sum);
        }

        StringBuilder canonical = new StringBuilder();
        canonical.append("restaurant_id=").append(request.restaurantId()).append(';');
        for (Map.Entry<String, Integer> entry : aggregated.entrySet()) {
            canonical.append(entry.getKey()).append('=').append(entry.getValue()).append(';');
        }

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
