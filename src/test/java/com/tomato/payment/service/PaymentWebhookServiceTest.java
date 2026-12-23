package com.tomato.payment.service;

import com.tomato.common.exception.ApiException;
import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.payment.dto.PaymentWebhookResponse;
import com.tomato.payment.entity.PaymentEntity;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.WebhookEventRepository;
import com.tomato.payment.signature.PaymentWebhookProperties;
import com.tomato.payment.signature.WebhookHmacCalculator;
import com.tomato.payment.signature.WebhookSignatureParser;
import com.tomato.payment.signature.WebhookSignatureVerifier;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PaymentWebhookServiceTest {

    private static final String SECRET = "whsec_aiopen_r2_test";
    private static final long NOW_SECONDS = 1734960000L;
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.ofEpochSecond(NOW_SECONDS), ZoneOffset.UTC);

    private WebhookHmacCalculator hmacCalculator;
    private WebhookEventRepository webhookEventRepository;
    private PaymentRepository paymentRepository;
    private OrderRepository orderRepository;
    private PaymentWebhookService service;

    @BeforeEach
    void setUp() {
        hmacCalculator = new WebhookHmacCalculator(new PaymentWebhookProperties(SECRET, 300));
        WebhookSignatureVerifier verifier =
                new WebhookSignatureVerifier(new WebhookSignatureParser(), hmacCalculator, 300, FIXED_CLOCK);
        PaymentWebhookValidator validator = new PaymentWebhookValidator(new ObjectMapper());
        webhookEventRepository = mock(WebhookEventRepository.class);
        paymentRepository = mock(PaymentRepository.class);
        orderRepository = mock(OrderRepository.class);
        service = new PaymentWebhookService(
                verifier, validator, webhookEventRepository, paymentRepository, orderRepository);

        when(webhookEventRepository.claim(any(UUID.class), anyString(), anyString(), any(Instant.class)))
                .thenAnswer(inv -> Optional.of(inv.getArgument(0)));
        when(orderRepository.save(any(OrderEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentRepository.save(any(PaymentEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void processesValidPaymentOnceAndUpdatesOrderAndPaymentInOrder() {
        UUID orderId = UUID.randomUUID();
        OrderEntity order = newOrder(orderId, PaymentStatus.PENDING, new BigDecimal("350.00"));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        byte[] rawBody = payload("evt_valid_1", "payment.succeeded", orderId.toString(), "350.00");
        PaymentWebhookResponse response = service.handleWebhook(rawBody, sign(NOW_SECONDS, rawBody));

        assertThat(response.status()).isEqualTo("processed");
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);

        ArgumentCaptor<PaymentEntity> paymentCaptor = ArgumentCaptor.forClass(PaymentEntity.class);
        InOrder inOrder = inOrder(webhookEventRepository, orderRepository, paymentRepository);
        inOrder.verify(webhookEventRepository).claim(any(UUID.class), eq("evt_valid_1"), eq("payment.succeeded"), any(Instant.class));
        inOrder.verify(orderRepository).findByIdForUpdate(orderId);
        inOrder.verify(orderRepository).save(order);
        inOrder.verify(paymentRepository).save(paymentCaptor.capture());

        PaymentEntity savedPayment = paymentCaptor.getValue();
        assertThat(savedPayment.getOrderId()).isEqualTo(orderId);
        assertThat(savedPayment.getAmount()).isEqualByComparingTo("350.00");
        assertThat(savedPayment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(savedPayment.getProviderReference()).isEqualTo("evt_valid_1");
    }

    @Test
    void returnsDuplicateSuccessWithoutTouchingOrderOrPayment() {
        UUID orderId = UUID.randomUUID();
        byte[] rawBody = payload("evt_dup_1", "payment.succeeded", orderId.toString(), "350.00");
        when(webhookEventRepository.claim(any(UUID.class), eq("evt_dup_1"), eq("payment.succeeded"), any(Instant.class)))
                .thenReturn(Optional.empty());

        PaymentWebhookResponse response = service.handleWebhook(rawBody, sign(NOW_SECONDS, rawBody));

        assertThat(response.status()).isEqualTo("duplicate");
        verifyNoInteractions(orderRepository, paymentRepository);
    }

    @Test
    void skipsDuplicatePaymentInsertWhenDistinctEventHitsAlreadyPaidOrder() {
        UUID orderId = UUID.randomUUID();
        OrderEntity alreadyPaidOrder = newOrder(orderId, PaymentStatus.PAID, new BigDecimal("350.00"));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(alreadyPaidOrder));

        byte[] rawBody = payload("evt_second_id", "payment.succeeded", orderId.toString(), "350.00");
        PaymentWebhookResponse response = service.handleWebhook(rawBody, sign(NOW_SECONDS, rawBody));

        assertThat(response.status()).isEqualTo("already_paid");
        verify(orderRepository, never()).save(any());
        verify(paymentRepository, never()).save(any());
    }

    @Test
    void rejectsForgedStaleAndMalformedSignaturesBeforeTouchingRepositories() {
        UUID orderId = UUID.randomUUID();
        byte[] rawBody = payload("evt_bad_sig", "payment.succeeded", orderId.toString(), "350.00");

        // Forged signature
        assertApiError(rawBody, "t=" + NOW_SECONDS + ",v1=" + "0".repeat(64), HttpStatus.UNAUTHORIZED);
        // Stale signature (older than 300s)
        assertApiError(rawBody, sign(NOW_SECONDS - 301, rawBody), HttpStatus.UNAUTHORIZED);
        // Malformed header
        assertApiError(rawBody, "invalid-header", HttpStatus.UNAUTHORIZED);

        verifyNoInteractions(webhookEventRepository, orderRepository, paymentRepository);
    }

    @Test
    void rejectsMalformedPayloadWrongAmountAndUnknownOrder() {
        UUID orderId = UUID.randomUUID();
        byte[] malformedJson = "{bad-json".getBytes(StandardCharsets.UTF_8);
        assertApiError(malformedJson, sign(NOW_SECONDS, malformedJson), HttpStatus.BAD_REQUEST);

        OrderEntity order = newOrder(orderId, PaymentStatus.PENDING, new BigDecimal("350.00"));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        byte[] wrongAmount = payload("evt_wrong_amt", "payment.succeeded", orderId.toString(), "349.99");
        assertApiError(wrongAmount, sign(NOW_SECONDS, wrongAmount), HttpStatus.BAD_REQUEST);
        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);

        UUID missingOrderId = UUID.randomUUID();
        when(orderRepository.findByIdForUpdate(missingOrderId)).thenReturn(Optional.empty());
        byte[] unknownOrder = payload("evt_missing", "payment.succeeded", missingOrderId.toString(), "350.00");
        assertApiError(unknownOrder, sign(NOW_SECONDS, unknownOrder), HttpStatus.NOT_FOUND);

        verify(orderRepository, never()).save(any());
        verify(paymentRepository, never()).save(any());
    }

    private void assertApiError(byte[] body, String header, HttpStatus expectedStatus) {
        assertThatThrownBy(() -> service.handleWebhook(body, header))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(expectedStatus);
    }

    private String sign(long timestampSeconds, byte[] body) {
        return "t=" + timestampSeconds + ",v1=" + hmacCalculator.computeHmacHex(timestampSeconds, body);
    }

    private static byte[] payload(String eventId, String type, String orderId, String amount) {
        return """
                {
                  "id": "%s",
                  "type": "%s",
                  "data": {
                    "order_id": "%s",
                    "amount": %s
                  }
                }
                """.formatted(eventId, type, orderId, amount).getBytes(StandardCharsets.UTF_8);
    }

    private static OrderEntity newOrder(UUID orderId, PaymentStatus paymentStatus, BigDecimal total) {
        return new OrderEntity(
                orderId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                OrderStatus.PLACED,
                paymentStatus,
                total.subtract(new BigDecimal("50.00")),
                new BigDecimal("50.00"),
                total,
                Instant.ofEpochSecond(NOW_SECONDS)
        );
    }
}
