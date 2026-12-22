package com.tomato.order.service;

import com.tomato.common.exception.ApiException;
import com.tomato.order.dto.CreateOrderItemRequest;
import com.tomato.order.service.MenuPricingService.OrderPricing;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MenuPricingServiceTest {

    private final MenuPricingService pricingService = new MenuPricingService();

    @Test
    void calculatesSubtotalDeliveryFeeAndTotalFromServerCatalog() {
        OrderPricing single = pricingService.calculate(List.of(
                new CreateOrderItemRequest("MARGHERITA", 1)
        ));
        assertThat(single.subtotal()).isEqualByComparingTo("300.00");
        assertThat(single.deliveryFee()).isEqualByComparingTo("50.00");
        assertThat(single.total()).isEqualByComparingTo("350.00");

        OrderPricing multiple = pricingService.calculate(List.of(
                new CreateOrderItemRequest("  margherita ", 2),
                new CreateOrderItemRequest("coke", 3)
        ));
        assertThat(multiple.subtotal()).isEqualByComparingTo("780.00");
        assertThat(multiple.deliveryFee()).isEqualByComparingTo("50.00");
        assertThat(multiple.total()).isEqualByComparingTo("830.00");
    }

    @Test
    void sumsDuplicateItemLinesAccurately() {
        OrderPricing pricing = pricingService.calculate(List.of(
                new CreateOrderItemRequest("FRIES", 1),
                new CreateOrderItemRequest("FRIES", 2)
        ));

        assertThat(pricing.subtotal()).isEqualByComparingTo(new BigDecimal("360.00"));
        assertThat(pricing.total()).isEqualByComparingTo(new BigDecimal("410.00"));
    }

    @Test
    void rejectsUnknownMenuItemWith400BadRequest() {
        assertThatThrownBy(() -> pricingService.calculate(List.of(
                new CreateOrderItemRequest("UNICORN_PIZZA", 1)
        )))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("UNICORN_PIZZA")
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void rejectsEmptyListAndNonPositiveQuantity() {
        assertThatThrownBy(() -> pricingService.calculate(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> pricingService.calculate(List.of(
                new CreateOrderItemRequest("MARGHERITA", 0)
        )))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
