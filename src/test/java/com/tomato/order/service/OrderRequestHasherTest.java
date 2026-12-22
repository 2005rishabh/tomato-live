package com.tomato.order.service;

import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.dto.CreateOrderRequest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OrderRequestHasherTest {

    private final OrderRequestHasher hasher = new OrderRequestHasher();

    @Test
    void producesIdentical64CharHexHashForEquivalentCanonicalPayloads() {
        UUID restaurantId = UUID.randomUUID();

        CreateOrderRequest first = new CreateOrderRequest(restaurantId, List.of(
                new CreateOrderItemRequest("MARGHERITA", 2),
                new CreateOrderItemRequest("COKE", 3)
        ));
        CreateOrderRequest reordered = new CreateOrderRequest(restaurantId, List.of(
                new CreateOrderItemRequest("  coke ", 1),
                new CreateOrderItemRequest("margherita", 2),
                new CreateOrderItemRequest("COKE", 2)
        ));

        String hash1 = hasher.hash(first);
        String hash2 = hasher.hash(reordered);

        assertThat(hash1).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(hash1).isEqualTo(hash2);
    }

    @Test
    void producesDifferentHashesForDifferentRestaurantItemOrQuantity() {
        UUID restA = UUID.randomUUID();
        UUID restB = UUID.randomUUID();

        String base = hasher.hash(new CreateOrderRequest(
                restA, List.of(new CreateOrderItemRequest("MARGHERITA", 2))));

        String diffRestaurant = hasher.hash(new CreateOrderRequest(
                restB, List.of(new CreateOrderItemRequest("MARGHERITA", 2))));
        String diffItem = hasher.hash(new CreateOrderRequest(
                restA, List.of(new CreateOrderItemRequest("PEPPERONI", 2))));
        String diffQuantity = hasher.hash(new CreateOrderRequest(
                restA, List.of(new CreateOrderItemRequest("MARGHERITA", 1))));

        assertThat(base)
                .isNotEqualTo(diffRestaurant)
                .isNotEqualTo(diffItem)
                .isNotEqualTo(diffQuantity);
    }
}
