package com.tomato.payment.signature;

import com.tomato.common.exception.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignatureVerifierTest {

    private static final String SECRET = "whsec_aiopen_r2_test";
    private static final long TIMESTAMP = 1734960000L;
    private static final long TOLERANCE_SECONDS = 300L;
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.ofEpochSecond(TIMESTAMP), ZoneOffset.UTC);

    private final WebhookSignatureParser parser = new WebhookSignatureParser();
    private final WebhookHmacCalculator calculator =
            new WebhookHmacCalculator(new PaymentWebhookProperties(SECRET, TOLERANCE_SECONDS));
    private final WebhookSignatureVerifier verifier =
            new WebhookSignatureVerifier(parser, calculator, TOLERANCE_SECONDS, FIXED_CLOCK);

    @Test
    void acceptsValidSignatureIncludingUppercaseHexV1() {
        byte[] rawBody = "{\"id\":\"evt_123\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"ORD-101\",\"amount\":350.00}}"
                .getBytes(StandardCharsets.UTF_8);
        String validHex = calculator.computeHmacHex(TIMESTAMP, rawBody);

        WebhookSignatureHeader header = verifier.verify(rawBody, "t=" + TIMESTAMP + ",v1=" + validHex);
        assertThat(header.timestampSeconds()).isEqualTo(TIMESTAMP);
        assertThat(header.v1Signature()).isEqualTo(validHex);

        WebhookSignatureHeader upperHeader =
                verifier.verify(rawBody, "t=" + TIMESTAMP + ", v1=" + validHex.toUpperCase());
        assertThat(upperHeader.v1Signature()).isEqualTo(validHex);
    }

    @Test
    void acceptsTimestampsOnExactToleranceBoundaries() {
        byte[] rawBody = "{\"id\":\"evt_boundary\"}".getBytes(StandardCharsets.UTF_8);

        long oldestAllowed = TIMESTAMP - TOLERANCE_SECONDS;
        String oldestHeader = "t=" + oldestAllowed + ",v1=" + calculator.computeHmacHex(oldestAllowed, rawBody);
        assertThat(verifier.verify(rawBody, oldestHeader).timestampSeconds()).isEqualTo(oldestAllowed);

        long newestAllowed = TIMESTAMP + TOLERANCE_SECONDS;
        String newestHeader = "t=" + newestAllowed + ",v1=" + calculator.computeHmacHex(newestAllowed, rawBody);
        assertThat(verifier.verify(rawBody, newestHeader).timestampSeconds()).isEqualTo(newestAllowed);
    }

    @Test
    void rejectsStaleAndFarFutureSignedTimestampsWith401() {
        byte[] rawBody = "{\"id\":\"evt_stale\"}".getBytes(StandardCharsets.UTF_8);

        long stale = TIMESTAMP - TOLERANCE_SECONDS - 1;
        assertUnauthorized(rawBody, "t=" + stale + ",v1=" + calculator.computeHmacHex(stale, rawBody));

        long veryOld = 0L;
        assertUnauthorized(rawBody, "t=" + veryOld + ",v1=" + calculator.computeHmacHex(veryOld, rawBody));

        long farFuture = TIMESTAMP + TOLERANCE_SECONDS + 1;
        assertUnauthorized(rawBody, "t=" + farFuture + ",v1=" + calculator.computeHmacHex(farFuture, rawBody));

        long maxLong = Long.MAX_VALUE;
        assertUnauthorized(rawBody, "t=" + maxLong + ",v1=" + calculator.computeHmacHex(maxLong, rawBody));
    }

    @Test
    void rejectsSingleCharacterForgedSignatureWith401() {
        byte[] rawBody = "{\"id\":\"evt_123\"}".getBytes(StandardCharsets.UTF_8);
        String validHex = calculator.computeHmacHex(TIMESTAMP, rawBody);
        char lastChar = validHex.charAt(validHex.length() - 1);
        char flipped = lastChar == '0' ? '1' : '0';
        String forgedHex = validHex.substring(0, validHex.length() - 1) + flipped;

        assertUnauthorized(rawBody, "t=" + TIMESTAMP + ",v1=" + forgedHex);
    }

    @Test
    void rejectsTamperedWhitespaceModifiedTimestampAndWrongSecretWith401() {
        byte[] signedBody = "{\"id\":\"evt_123\",\"amount\":350.00}".getBytes(StandardCharsets.UTF_8);
        byte[] reformattedBody = "{\"id\": \"evt_123\",\"amount\":350.00}".getBytes(StandardCharsets.UTF_8);
        String validHeader = "t=" + TIMESTAMP + ",v1=" + calculator.computeHmacHex(TIMESTAMP, signedBody);

        assertUnauthorized(reformattedBody, validHeader);

        String wrongTimestampHeader =
                "t=" + (TIMESTAMP + 1) + ",v1=" + calculator.computeHmacHex(TIMESTAMP, signedBody);
        assertUnauthorized(signedBody, wrongTimestampHeader);

        WebhookHmacCalculator otherSecretCalculator =
                new WebhookHmacCalculator(new PaymentWebhookProperties("wrong-secret", TOLERANCE_SECONDS));
        String wrongSecretHeader =
                "t=" + TIMESTAMP + ",v1=" + otherSecretCalculator.computeHmacHex(TIMESTAMP, signedBody);
        assertUnauthorized(signedBody, wrongSecretHeader);
    }

    @Test
    void rejectsMalformedHeadersWith401() {
        byte[] rawBody = "{\"id\":\"evt_123\"}".getBytes(StandardCharsets.UTF_8);
        assertUnauthorized(rawBody, null);
        assertUnauthorized(rawBody, "");
        assertUnauthorized(rawBody, "t=" + TIMESTAMP);
        assertUnauthorized(rawBody, "v1=" + "0".repeat(64));
        assertUnauthorized(rawBody, "t=abc,v1=" + "0".repeat(64));
        assertUnauthorized(rawBody, "t=" + TIMESTAMP + ",v1=not-hex");
        assertUnauthorized(rawBody, "t=" + TIMESTAMP + ",v1=deadbeef");
        assertUnauthorized(rawBody, "t=" + TIMESTAMP + ",t=" + TIMESTAMP + ",v1=" + "0".repeat(64));
    }

    @Test
    void rejectsNullRawBodyAndNonPositiveTolerance() {
        assertThatThrownBy(() -> verifier.verify(null, "t=" + TIMESTAMP + ",v1=" + "0".repeat(64)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new WebhookSignatureVerifier(parser, calculator, 0, FIXED_CLOCK))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assertUnauthorized(byte[] rawBody, String signatureHeader) {
        assertThatThrownBy(() -> verifier.verify(rawBody, signatureHeader))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
