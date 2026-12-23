package com.tomato.payment.signature;

import com.tomato.common.exception.ApiException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Parses {@code X-Signature} headers of the form {@code t=<unix-seconds>,v1=<hex-hmac-sha256>}.
 */
@Component
public class WebhookSignatureParser {

    private static final Pattern DIGITS_ONLY = Pattern.compile("^[0-9]+$");
    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-fA-F]{64}$");

    public WebhookSignatureHeader parse(String headerValue) {
        if (headerValue == null || headerValue.isBlank()) {
            throw unauthorized("Missing X-Signature header");
        }

        Long timestampSeconds = null;
        String v1Signature = null;

        String[] parts = headerValue.split(",", -1);
        for (String rawPart : parts) {
            String part = rawPart.trim();
            if (part.isEmpty()) {
                throw unauthorized("Malformed X-Signature header");
            }

            int equalsIndex = part.indexOf('=');
            if (equalsIndex <= 0 || equalsIndex >= part.length() - 1) {
                throw unauthorized("Malformed X-Signature header");
            }

            String key = part.substring(0, equalsIndex).trim();
            String value = part.substring(equalsIndex + 1).trim();
            if (key.isEmpty() || value.isEmpty()) {
                throw unauthorized("Malformed X-Signature header");
            }

            switch (key) {
                case "t" -> {
                    if (timestampSeconds != null) {
                        throw unauthorized("Duplicate timestamp in X-Signature header");
                    }
                    timestampSeconds = parseTimestamp(value);
                }
                case "v1" -> {
                    if (v1Signature != null) {
                        throw unauthorized("Duplicate v1 signature in X-Signature header");
                    }
                    if (!SHA256_HEX.matcher(value).matches()) {
                        throw unauthorized("Malformed v1 signature in X-Signature header");
                    }
                    v1Signature = value.toLowerCase(Locale.ROOT);
                }
                default -> {
                    // Ignore unknown signature scheme fields so future versions do not break parsing.
                }
            }
        }

        if (timestampSeconds == null) {
            throw unauthorized("Missing timestamp in X-Signature header");
        }
        if (v1Signature == null) {
            throw unauthorized("Missing v1 signature in X-Signature header");
        }

        return new WebhookSignatureHeader(timestampSeconds, v1Signature);
    }

    private long parseTimestamp(String value) {
        if (!DIGITS_ONLY.matcher(value).matches()) {
            throw unauthorized("Malformed timestamp in X-Signature header");
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw unauthorized("Timestamp out of range in X-Signature header");
        }
    }

    private static ApiException unauthorized(String message) {
        return new ApiException(HttpStatus.UNAUTHORIZED, message);
    }
}
