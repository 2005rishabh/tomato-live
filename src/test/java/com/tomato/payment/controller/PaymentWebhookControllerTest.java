package com.tomato.payment.controller;

import com.tomato.payment.dto.PaymentWebhookResponse;
import com.tomato.payment.service.PaymentWebhookService;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PaymentWebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentWebhookService paymentWebhookService;

    @Test
    void forwardsExactRawBodyBytesAndSignatureHeaderWithoutJwt() throws Exception {
        String rawJson = "{  \"type\":\"payment.succeeded\",  \"id\" : \"evt_123\",\n  \"data\":{\"order_id\":\"ORD-101\",\"amount\":350.00} }\n";
        byte[] expectedBytes = rawJson.getBytes(StandardCharsets.UTF_8);
        String signature = "t=1734960000,v1=abcdef";

        when(paymentWebhookService.handleWebhook(any(byte[].class), eq(signature)))
                .thenReturn(new PaymentWebhookResponse("received"));

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .content(expectedBytes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("received"));

        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(paymentWebhookService).handleWebhook(bodyCaptor.capture(), eq(signature));
        assertThat(bodyCaptor.getValue()).isEqualTo(expectedBytes);
    }

    @Test
    void doesNotParseJsonBeforePassingRawBytesToService() throws Exception {
        byte[] invalidJsonBytes = "{not valid json — é".getBytes(StandardCharsets.UTF_8);
        String signature = "t=1734960000,v1=0000";

        when(paymentWebhookService.handleWebhook(any(byte[].class), eq(signature)))
                .thenReturn(new PaymentWebhookResponse("received"));

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON_VALUE + ";charset=UTF-8")
                        .header("X-Signature", signature)
                        .content(invalidJsonBytes))
                .andExpect(status().isOk());

        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(paymentWebhookService).handleWebhook(bodyCaptor.capture(), eq(signature));
        assertThat(bodyCaptor.getValue()).isEqualTo(invalidJsonBytes);
    }

    @Test
    void passesEmptyByteArrayWhenBodyIsEmptyAndNullWhenSignatureMissing() throws Exception {
        when(paymentWebhookService.handleWebhook(any(byte[].class), eq(null)))
                .thenReturn(new PaymentWebhookResponse("received"));

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(status().isOk());

        ArgumentCaptor<byte[]> bodyCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(paymentWebhookService).handleWebhook(bodyCaptor.capture(), eq(null));
        assertThat(bodyCaptor.getValue()).isEmpty();
    }
}
