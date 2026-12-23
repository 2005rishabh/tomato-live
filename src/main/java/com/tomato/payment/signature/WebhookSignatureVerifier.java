package com.tomato.payment.signature;

import com.tomato.common.exception.ApiException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Verifies {@code X-Signature} format, bounded timestamp tolerance, and HMAC-SHA256
 * digest against exact raw request bytes using a constant-time comparison
 * ({@link MessageDigest#isEqual}).
 */
@Component
public class WebhookSignatureVerifier {

    private static final HexFormat HEX_FORMAT = HexFormat.of();

    private final WebhookSignatureParser signatureParser;
    private final WebhookHmacCalculator hmacCalculator;
    private final long timestampToleranceSeconds;
    private final Clock clock;

    @Autowired
    public WebhookSignatureVerifier(
            WebhookSignatureParser signatureParser,
            WebhookHmacCalculator hmacCalculator,
            PaymentWebhookProperties properties
    ) {
        this(signatureParser, hmacCalculator, properties.timestampToleranceSeconds(), Clock.systemUTC());
    }

    public WebhookSignatureVerifier(
            WebhookSignatureParser signatureParser,
            WebhookHmacCalculator hmacCalculator,
            long timestampToleranceSeconds,
            Clock clock
    ) {
        this.signatureParser = Objects.requireNonNull(signatureParser, "signatureParser must not be null");
        this.hmacCalculator = Objects.requireNonNull(hmacCalculator, "hmacCalculator must not be null");
        if (timestampToleranceSeconds <= 0) {
            throw new IllegalArgumentException("timestampToleranceSeconds must be positive");
        }
        this.timestampToleranceSeconds = timestampToleranceSeconds;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public WebhookSignatureHeader verify(byte[] rawBody, String signatureHeader) {
        Objects.requireNonNull(rawBody, "rawBody must not be null");
        WebhookSignatureHeader parsed = signatureParser.parse(signatureHeader);

        // Enforce bounded timestamp window before HMAC computation to reject stale/replayed requests.
        verifyTimestampWithinTolerance(parsed.timestampSeconds());

        byte[] expectedBytes = hmacCalculator.computeHmac(parsed.timestampSeconds(), rawBody);
        byte[] providedBytes = HEX_FORMAT.parseHex(parsed.v1Signature());

        if (!MessageDigest.isEqual(expectedBytes, providedBytes)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid webhook signature");
        }
        return parsed;
    }

    private void verifyTimestampWithinTolerance(long timestampSeconds) {
        long nowSeconds = clock.instant().getEpochSecond();
        long deltaSeconds;
        try {
            deltaSeconds = Math.abs(Math.subtractExact(nowSeconds, timestampSeconds));
        } catch (ArithmeticException ex) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED, "Webhook signature timestamp is outside allowed tolerance");
        }
        if (deltaSeconds < 0 || deltaSeconds > timestampToleranceSeconds) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED, "Webhook signature timestamp is outside allowed tolerance");
        }
    }
}
