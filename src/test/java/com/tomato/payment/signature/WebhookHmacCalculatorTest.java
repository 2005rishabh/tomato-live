package com.tomato.payment.signature;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookHmacCalculatorTest {

    private static final String SECRET = "whsec_aiopen_r2_test";

    private final WebhookHmacCalculator calculator =
            new WebhookHmacCalculator(new PaymentWebhookProperties(SECRET, 300));

    @Test
    void computesExpectedHmacSha256OverTimestampDotRawBody() throws Exception {
        long timestamp = 1734960000L;
        byte[] rawBody = "{\"id\":\"evt_123\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"ORD-101\",\"amount\":350.00}}"
                .getBytes(StandardCharsets.UTF_8);

        byte[] expectedBytes = referenceHmac(SECRET, timestamp, rawBody);
        String expectedHex = HexFormat.of().formatHex(expectedBytes);

        assertThat(calculator.computeHmac(timestamp, rawBody)).isEqualTo(expectedBytes).hasSize(32);
        assertThat(calculator.computeHmacHex(timestamp, rawBody)).isEqualTo(expectedHex).hasSize(64);
    }

    @Test
    void preservesExactRawBytesSensitivityIncludingWhitespaceAndUtf8() throws Exception {
        long timestamp = 1734960000L;
        byte[] compact = "{\"id\":\"evt_1\",\"note\":\"café\"}".getBytes(StandardCharsets.UTF_8);
        byte[] spaced = "{\"id\": \"evt_1\",\"note\":\"café\"}".getBytes(StandardCharsets.UTF_8);
        byte[] trailingNewline = "{\"id\":\"evt_1\",\"note\":\"café\"}\n".getBytes(StandardCharsets.UTF_8);

        String compactHex = calculator.computeHmacHex(timestamp, compact);
        String spacedHex = calculator.computeHmacHex(timestamp, spaced);
        String newlineHex = calculator.computeHmacHex(timestamp, trailingNewline);

        assertThat(compactHex).isEqualTo(HexFormat.of().formatHex(referenceHmac(SECRET, timestamp, compact)));
        assertThat(spacedHex).isNotEqualTo(compactHex);
        assertThat(newlineHex).isNotEqualTo(compactHex);
        assertThat(calculator.computeHmacHex(timestamp + 1, compact)).isNotEqualTo(compactHex);
    }

    @Test
    void computesHmacForEmptyRawBodyAndArbitraryBytes() throws Exception {
        long timestamp = 1734960000L;
        byte[] empty = new byte[0];
        byte[] binary = new byte[]{0x00, (byte) 0xff, (byte) 0x80, 0x0a};

        assertThat(calculator.computeHmac(timestamp, empty)).isEqualTo(referenceHmac(SECRET, timestamp, empty));
        assertThat(calculator.computeHmac(timestamp, binary)).isEqualTo(referenceHmac(SECRET, timestamp, binary));
    }

    @Test
    void rejectsBlankSecretAndNullBody() {
        assertThatThrownBy(() -> new WebhookHmacCalculator(new PaymentWebhookProperties("   ", 300)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new WebhookHmacCalculator(new PaymentWebhookProperties(null, 300)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> calculator.computeHmac(1734960000L, null))
                .isInstanceOf(NullPointerException.class);
    }

    private static byte[] referenceHmac(String secret, long timestamp, byte[] rawBody) throws Exception {
        byte[] prefix = (timestamp + ".").getBytes(StandardCharsets.UTF_8);
        byte[] message = new byte[prefix.length + rawBody.length];
        System.arraycopy(prefix, 0, message, 0, prefix.length);
        System.arraycopy(rawBody, 0, message, prefix.length, rawBody.length);

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(message);
    }
}
