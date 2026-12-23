package com.tomato.order.dto;

import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class OrderDtoValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void deserializesAndValidatesCreateOrderRequest() {
        UUID restaurantId = UUID.randomUUID();
        String json = """
                {
                  "restaurant_id": "%s",
                  "items": [
                    { "item_id": "MARGHERITA", "quantity": 2 },
                    { "item_id": "COKE", "quantity": 1 }
                  ],
                  "total": 1.00,
                  "payment_status": "PAID"
                }
                """.formatted(restaurantId);

        CreateOrderRequest request = objectMapper.readValue(json, CreateOrderRequest.class);

        assertThat(request.restaurantId()).isEqualTo(restaurantId);
        assertThat(request.items()).hasSize(2);
        assertThat(request.items().get(0).itemId()).isEqualTo("MARGHERITA");
        assertThat(request.items().get(0).quantity()).isEqualTo(2);
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void rejectsInvalidCreateOrderRequests() {
        UUID restaurantId = UUID.randomUUID();

        assertThat(validator.validate(new CreateOrderRequest(
                null, List.of(new CreateOrderItemRequest("MARGHERITA", 1))))).isNotEmpty();

        assertThat(validator.validate(new CreateOrderRequest(restaurantId, List.of()))).isNotEmpty();

        assertThat(validator.validate(new CreateOrderRequest(restaurantId, null))).isNotEmpty();

        assertThat(validator.validate(new CreateOrderRequest(
                restaurantId, List.of(new CreateOrderItemRequest("   ", 1))))).isNotEmpty();

        assertThat(validator.validate(new CreateOrderRequest(
                restaurantId, List.of(new CreateOrderItemRequest("MARGHERITA", 0))))).isNotEmpty();

        assertThat(validator.validate(new CreateOrderRequest(
                restaurantId, List.of(new CreateOrderItemRequest("MARGHERITA", 101))))).isNotEmpty();

        List<CreateOrderItemRequest> tooMany = IntStream.range(0, 51)
                .mapToObj(i -> new CreateOrderItemRequest("ITEM-" + i, 1))
                .toList();
        assertThat(validator.validate(new CreateOrderRequest(restaurantId, tooMany))).isNotEmpty();
    }

    @Test
    void validatesUpdateOrderStatusRequest() {
        UpdateOrderStatusRequest valid = objectMapper.readValue("{\"status\":\"READY\"}", UpdateOrderStatusRequest.class);
        assertThat(valid.status()).isEqualTo(OrderStatus.READY);
        assertThat(validator.validate(valid)).isEmpty();

        assertThat(validator.validate(new UpdateOrderStatusRequest(null))).isNotEmpty();
    }

    @Test
    void serializesOrderResponseWithRequiredKeysAndTwoDecimalMoney() {
        Instant now = Instant.parse("2026-12-23T00:00:00Z");
        OrderResponse response = new OrderResponse(
                "ORD-101",
                OrderStatus.PLACED,
                new BigDecimal("350"),
                "CUST-1",
                "REST-1",
                null,
                PaymentStatus.PENDING,
                new BigDecimal("300.0"),
                new BigDecimal("50"),
                now,
                now
        );

        JsonNode node = objectMapper.valueToTree(response);

        assertThat(node.propertyNames()).contains(
                "id",
                "status",
                "total",
                "customer_id",
                "restaurant_id",
                "rider_id",
                "payment_status",
                "subtotal",
                "delivery_fee",
                "created_at",
                "updated_at"
        );
        assertThat(node.get("id").asString()).isEqualTo("ORD-101");
        assertThat(node.get("status").asString()).isEqualTo("PLACED");
        assertThat(node.get("total").decimalValue()).isEqualByComparingTo("350.00");
        assertThat(node.get("total").toString()).isEqualTo("350.00");
        assertThat(node.get("subtotal").toString()).isEqualTo("300.00");
        assertThat(node.get("delivery_fee").toString()).isEqualTo("50.00");
        assertThat(node.get("payment_status").asString()).isEqualTo("PENDING");
        assertThat(node.get("rider_id").isNull()).isTrue();
    }

    @Test
    void enforcesNonNullRequiredContractFieldsOnOrderResponse() {
        Instant now = Instant.parse("2026-12-23T00:00:00Z");

        assertThatThrownBy(() -> new OrderResponse(
                " ", OrderStatus.PLACED, new BigDecimal("350.00"),
                "C", "R", null, PaymentStatus.PENDING, null, null, now, now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OrderResponse(
                "ORD-1", null, new BigDecimal("350.00"),
                "C", "R", null, PaymentStatus.PENDING, null, null, now, now))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new OrderResponse(
                "ORD-1", OrderStatus.PLACED, null,
                "C", "R", null, PaymentStatus.PENDING, null, null, now, now))
                .isInstanceOf(NullPointerException.class);
    }
}
