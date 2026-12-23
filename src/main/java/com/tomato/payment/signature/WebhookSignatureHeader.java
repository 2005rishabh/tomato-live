package com.tomato.payment.signature;

/**
 * Parsed components of the {@code X-Signature: t=<unix-seconds>,v1=<hex-hmac-sha256>} header.
 */
public record WebhookSignatureHeader(long timestampSeconds, String v1Signature) {

    public WebhookSignatureHeader {
        if (timestampSeconds < 0) {
            throw new IllegalArgumentException("timestampSeconds must not be negative");
        }
        if (v1Signature == null || v1Signature.isBlank()) {
            throw new IllegalArgumentException("v1Signature must not be blank");
        }
    }
}
