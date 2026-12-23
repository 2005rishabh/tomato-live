package com.tomato.payment.service;

import com.tomato.payment.dto.PaymentWebhookResponse;
import org.springframework.stereotype.Service;

/**
 * Handles signed payment webhooks starting from the exact raw request bytes.
 * Signature parsing, HMAC verification, replay protection, and payment persistence
 * are implemented in the following Section 3 tasks.
 */
@Service
public class PaymentWebhookService {

    public PaymentWebhookResponse handleWebhook(byte[] rawBody, String signatureHeader) {
        return new PaymentWebhookResponse("received");
    }
}
