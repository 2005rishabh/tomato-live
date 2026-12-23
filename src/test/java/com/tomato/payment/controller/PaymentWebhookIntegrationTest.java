package com.tomato.payment.controller;

import com.tomato.order.entity.OrderEntity;
import com.tomato.order.repository.OrderRepository;
import com.tomato.order.state.OrderStatus;
import com.tomato.order.state.PaymentStatus;
import com.tomato.payment.entity.PaymentEntity;
import com.tomato.payment.repository.PaymentRepository;
import com.tomato.payment.repository.WebhookEventRepository;
import com.tomato.payment.signature.WebhookHmacCalculator;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentWebhookIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private WebhookHmacCalculator hmacCalculator;

    @MockitoBean
    private WebhookEventRepository webhookEventRepository;

    @MockitoBean
    private PaymentRepository paymentRepository;

    @MockitoBean
    private OrderRepository orderRepository;

    @BeforeEach
    void setUp() {
        when(orderRepository.save(any(OrderEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentRepository.save(any(PaymentEntity.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void processesValidWebhookOnceAndReturnsSuccessOnDuplicateWithoutReprocessing() throws Exception {
        UUID orderId = UUID.randomUUID();
        OrderEntity order = newOrder(orderId, new BigDecimal("350.00"));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));

        AtomicBoolean firstClaim = new AtomicBoolean(true);
        when(webhookEventRepository.claim(any(UUID.class), eq("evt_int_1"), eq("payment.succeeded"), any(Instant.class)))
                .thenAnswer(inv -> firstClaim.getAndSet(false) ? Optional.of(inv.getArgument(0)) : Optional.empty());

        byte[] rawBody = payload("evt_int_1", "payment.succeeded", orderId.toString(), "350.00");
        String signature = sign(Instant.now().getEpochSecond(), rawBody);

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("processed"));

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .content(rawBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("duplicate"));

        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
        verify(orderRepository, times(1)).save(order);
        verify(paymentRepository, times(1)).save(any(PaymentEntity.class));
    }

    @Test
    void rejectsForgedStaleAndMalformedSignaturesWith401() throws Exception {
        UUID orderId = UUID.randomUUID();
        byte[] rawBody = payload("evt_sec_1", "payment.succeeded", orderId.toString(), "350.00");
        long now = Instant.now().getEpochSecond();

        // Forged
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "t=" + now + ",v1=" + "a".repeat(64))
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // Stale (10 minutes old)
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", sign(now - 600, rawBody))
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        // Malformed
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", "garbage")
                        .content(rawBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        verify(webhookEventRepository, never()).claim(any(), anyString(), anyString(), any());
        verify(paymentRepository, never()).save(any());
    }

    @Test
    void rejectsMalformedJsonWrongAmountAndUnknownOrder() throws Exception {
        long now = Instant.now().getEpochSecond();

        byte[] badJson = "{not-json".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", sign(now, badJson))
                        .content(badJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        UUID orderId = UUID.randomUUID();
        OrderEntity order = newOrder(orderId, new BigDecimal("350.00"));
        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(webhookEventRepository.claim(any(UUID.class), anyString(), anyString(), any(Instant.class)))
                .thenAnswer(inv -> Optional.of(inv.getArgument(0)));

        byte[] wrongAmount = payload("evt_amt_bad", "payment.succeeded", orderId.toString(), "350.01");
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", sign(now, wrongAmount))
                        .content(wrongAmount))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        UUID missingId = UUID.randomUUID();
        when(orderRepository.findByIdForUpdate(missingId)).thenReturn(Optional.empty());
        byte[] unknownOrder = payload("evt_unknown", "payment.succeeded", missingId.toString(), "350.00");
        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", sign(now, unknownOrder))
                        .content(unknownOrder))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));

        assertThat(order.getPaymentStatus()).isEqualTo(PaymentStatus.PENDING);
        verify(orderRepository, never()).save(any());
        verify(paymentRepository, never()).save(any());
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

    private static OrderEntity newOrder(UUID orderId, BigDecimal total) {
        return new OrderEntity(
                orderId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                OrderStatus.PLACED,
                PaymentStatus.PENDING,
                total.subtract(new BigDecimal("50.00")),
                new BigDecimal("50.00"),
                total,
                Instant.now()
        );
    }
}
