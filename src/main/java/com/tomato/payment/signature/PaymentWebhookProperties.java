package com.tomato.payment.signature;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.payment")
public record PaymentWebhookProperties(String webhookSecret, long timestampToleranceSeconds) {

    public static final long DEFAULT_TIMESTAMP_TOLERANCE_SECONDS = 300;

    public PaymentWebhookProperties {
        if (timestampToleranceSeconds <= 0) {
            timestampToleranceSeconds = DEFAULT_TIMESTAMP_TOLERANCE_SECONDS;
        }
    }
}
