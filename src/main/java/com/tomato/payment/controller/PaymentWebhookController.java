package com.tomato.payment.controller;

import com.tomato.payment.dto.PaymentWebhookResponse;
import com.tomato.payment.service.PaymentWebhookService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
public class PaymentWebhookController {

    public static final String SIGNATURE_HEADER = "X-Signature";

    private final PaymentWebhookService paymentWebhookService;

    public PaymentWebhookController(PaymentWebhookService paymentWebhookService) {
        this.paymentWebhookService = paymentWebhookService;
    }

    /**
     * Receives exact raw request bytes before any JSON deserialization so HMAC
     * verification always runs against the verbatim wire payload.
     */
    @PostMapping(value = "/webhook", consumes = MediaType.ALL_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PaymentWebhookResponse> receiveWebhook(
            @RequestHeader(value = SIGNATURE_HEADER, required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody
    ) {
        byte[] payload = rawBody != null ? rawBody : new byte[0];
        return ResponseEntity.ok(paymentWebhookService.handleWebhook(payload, signatureHeader));
    }
}
