package com.tomato.payment.service;

import com.tomato.common.exception.ApiException;
import com.tomato.payment.dto.ValidatedPaymentEvent;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentWebhookValidatorTest {

    private final PaymentWebhookValidator validator = new PaymentWebhookValidator(new ObjectMapper());

    @Test
    void parsesValidPaymentSucceededEventWithExactBigDecimalAmount() {
        UUID orderId = UUID.randomUUID();
        byte[] body = """
                {
                  "id": "evt_123",
                  "type": "payment.succeeded",
                  "data": {
                    "order_id": "%s",
                    "amount": 350.00
                  }
                }
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8);

        ValidatedPaymentEvent event = validator.parseAndValidate(body);

        assertThat(event.eventId()).isEqualTo("evt_123");
        assertThat(event.eventType()).isEqualTo("payment.succeeded");
        assertThat(event.orderId()).isEqualTo(orderId);
        assertThat(event.amount()).isEqualByComparingTo(new BigDecimal("350.00"));
    }

    @Test
    void rejectsMalformedJsonAndNonObjectRootWith400() {
        assertBadRequest("{not json".getBytes(StandardCharsets.UTF_8));
        assertBadRequest("[]".getBytes(StandardCharsets.UTF_8));
        assertBadRequest("null".getBytes(StandardCharsets.UTF_8));
        assertBadRequest(new byte[0]);
    }

    @Test
    void rejectsMissingBlankOrUnsupportedEventFieldsWith400() {
        UUID orderId = UUID.randomUUID();

        // Missing or blank id
        assertBadRequest("""
                {"type":"payment.succeeded","data":{"order_id":"%s","amount":350.00}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"   ","type":"payment.succeeded","data":{"order_id":"%s","amount":350.00}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));

        // Unsupported or missing event type
        assertBadRequest("""
                {"id":"evt_1","type":"payment.failed","data":{"order_id":"%s","amount":350.00}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"evt_1","data":{"order_id":"%s","amount":350.00}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));

        // Missing or non-object data
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded"}
                """.getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":"bad"}
                """.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void rejectsInvalidOrderIdAndInvalidAmountTypesWith400() {
        UUID orderId = UUID.randomUUID();

        // Missing or invalid UUID order_id
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":{"amount":350.00}}
                """.getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":{"order_id":"ORD-101","amount":350.00}}
                """.getBytes(StandardCharsets.UTF_8));

        // String, boolean, null, zero, or negative amount
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":{"order_id":"%s","amount":"350.00"}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":{"order_id":"%s","amount":true}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":{"order_id":"%s","amount":null}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":{"order_id":"%s","amount":0}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));
        assertBadRequest("""
                {"id":"evt_1","type":"payment.succeeded","data":{"order_id":"%s","amount":-10.00}}
                """.formatted(orderId).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void comparesAmountsExactlyWithBigDecimalNotDouble() {
        BigDecimal orderTotal = new BigDecimal("350.00");

        assertThatCode(() -> validator.validateAmountMatchesOrder(new BigDecimal("350"), orderTotal))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validateAmountMatchesOrder(new BigDecimal("350.0"), orderTotal))
                .doesNotThrowAnyException();
        assertThatCode(() -> validator.validateAmountMatchesOrder(new BigDecimal("350.000"), orderTotal))
                .doesNotThrowAnyException();

        assertAmountMismatch(new BigDecimal("349.99"), orderTotal);
        assertAmountMismatch(new BigDecimal("350.01"), orderTotal);
        assertAmountMismatch(new BigDecimal("350.00000000000001"), orderTotal);
    }

    private void assertBadRequest(byte[] rawBody) {
        assertThatThrownBy(() -> validator.parseAndValidate(rawBody))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private void assertAmountMismatch(BigDecimal webhookAmount, BigDecimal orderTotal) {
        assertThatThrownBy(() -> validator.validateAmountMatchesOrder(webhookAmount, orderTotal))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
