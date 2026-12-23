package com.tomato.payment.signature;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Computes {@code HMAC-SHA256(key = WEBHOOK_SECRET, message = UTF8("<t>.") || rawBody)}.
 *
 * <p>Operates directly on verbatim request bytes so non-canonical JSON formatting or
 * multi-byte UTF-8 sequences are never altered before signing.
 */
@Component
@EnableConfigurationProperties(PaymentWebhookProperties.class)
public class WebhookHmacCalculator {

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final HexFormat HEX_FORMAT = HexFormat.of();

    private final byte[] secretBytes;

    public WebhookHmacCalculator(PaymentWebhookProperties properties) {
        Objects.requireNonNull(properties, "PaymentWebhookProperties must not be null");
        String secret = properties.webhookSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("app.payment.webhook-secret (WEBHOOK_SECRET) must not be blank");
        }
        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
    }

    public byte[] computeHmac(long timestampSeconds, byte[] rawBody) {
        Objects.requireNonNull(rawBody, "rawBody must not be null");
        try {
            // Allocate a fresh Mac per call for thread safety without synchronization.
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
            mac.update((timestampSeconds + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(rawBody);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute webhook HMAC-SHA256", ex);
        }
    }

    public String computeHmacHex(long timestampSeconds, byte[] rawBody) {
        return HEX_FORMAT.formatHex(computeHmac(timestampSeconds, rawBody));
    }
}
