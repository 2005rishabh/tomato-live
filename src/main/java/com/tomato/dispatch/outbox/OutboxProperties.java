package com.tomato.dispatch.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.dispatch")
public record OutboxProperties(
        long pollMs,
        int batchSize,
        long leaseSeconds,
        int maxAttempts,
        long retryBaseDelayMs
) {

    public static final long DEFAULT_POLL_MS = 250L;
    public static final int DEFAULT_BATCH_SIZE = 20;
    public static final long DEFAULT_LEASE_SECONDS = 30L;
    public static final int DEFAULT_MAX_ATTEMPTS = 5;
    public static final long DEFAULT_RETRY_BASE_DELAY_MS = 500L;

    public OutboxProperties {
        if (pollMs <= 0) {
            pollMs = DEFAULT_POLL_MS;
        }
        if (batchSize <= 0) {
            batchSize = DEFAULT_BATCH_SIZE;
        }
        if (leaseSeconds <= 0) {
            leaseSeconds = DEFAULT_LEASE_SECONDS;
        }
        if (maxAttempts <= 0) {
            maxAttempts = DEFAULT_MAX_ATTEMPTS;
        }
        if (retryBaseDelayMs <= 0) {
            retryBaseDelayMs = DEFAULT_RETRY_BASE_DELAY_MS;
        }
    }
}
