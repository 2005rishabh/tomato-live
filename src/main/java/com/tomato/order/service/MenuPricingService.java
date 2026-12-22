package com.tomato.order.service;

import com.tomato.common.exception.ApiException;
import com.tomato.order.dto.CreateOrderItemRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Authoritative server-side menu pricing. Never accepts client-supplied prices or totals.
 */
@Service
public class MenuPricingService {

    public static final BigDecimal DEFAULT_DELIVERY_FEE = money("50.00");

    private static final Map<String, BigDecimal> DEFAULT_CATALOG = Map.of(
            "MARGHERITA", money("300.00"),
            "PEPPERONI", money("420.00"),
            "BIRYANI", money("280.00"),
            "BURGER", money("220.00"),
            "PASTA", money("260.00"),
            "FRIES", money("120.00"),
            "COKE", money("60.00"),
            "GARLIC_BREAD", money("150.00")
    );

    private final Map<String, BigDecimal> catalog;
    private final BigDecimal deliveryFee;

    public MenuPricingService() {
        this(DEFAULT_CATALOG, DEFAULT_DELIVERY_FEE);
    }

    public MenuPricingService(Map<String, BigDecimal> catalog, BigDecimal deliveryFee) {
        this.catalog = Map.copyOf(catalog);
        this.deliveryFee = scale(deliveryFee);
    }

    public OrderPricing calculate(List<CreateOrderItemRequest> items) {
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("items must not be empty");
        }

        BigDecimal subtotal = money("0.00");
        for (CreateOrderItemRequest item : items) {
            if (item == null || item.itemId() == null || item.itemId().isBlank()) {
                throw new IllegalArgumentException("item_id must not be blank");
            }
            if (item.quantity() <= 0) {
                throw new IllegalArgumentException("quantity must be >= 1");
            }
            String normalizedItemId = normalizeItemId(item.itemId());
            BigDecimal unitPrice = catalog.get(normalizedItemId);
            if (unitPrice == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Unknown menu item: " + normalizedItemId);
            }
            subtotal = subtotal.add(unitPrice.multiply(BigDecimal.valueOf(item.quantity())));
        }

        BigDecimal scaledSubtotal = scale(subtotal);
        BigDecimal total = scale(scaledSubtotal.add(deliveryFee));
        return new OrderPricing(scaledSubtotal, deliveryFee, total);
    }

    public static String normalizeItemId(String itemId) {
        return itemId.trim().toUpperCase(Locale.ROOT);
    }

    private static BigDecimal money(String amount) {
        return scale(new BigDecimal(amount));
    }

    private static BigDecimal scale(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    public record OrderPricing(BigDecimal subtotal, BigDecimal deliveryFee, BigDecimal total) {
    }
}
