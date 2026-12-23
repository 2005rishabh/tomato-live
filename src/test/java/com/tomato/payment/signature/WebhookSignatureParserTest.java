package com.tomato.payment.signature;

import com.tomato.common.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignatureParserTest {

    private static final String VALID_HEX =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private final WebhookSignatureParser parser = new WebhookSignatureParser();

    @Test
    void parsesValidTimestampAndLowercaseV1Signature() {
        WebhookSignatureHeader parsed = parser.parse("t=1734960000,v1=" + VALID_HEX);

        assertThat(parsed.timestampSeconds()).isEqualTo(1734960000L);
        assertThat(parsed.v1Signature()).isEqualTo(VALID_HEX);
    }

    @Test
    void allowsWhitespaceReversedOrderUppercaseHexAndUnknownFields() {
        String upperHex = VALID_HEX.toUpperCase();
        WebhookSignatureHeader parsed = parser.parse("v0=ignored, v1=" + upperHex + " , t=1734960001");

        assertThat(parsed.timestampSeconds()).isEqualTo(1734960001L);
        assertThat(parsed.v1Signature()).isEqualTo(VALID_HEX);
    }

    @Test
    void rejectsMissingOrBlankHeader() {
        assertUnauthorized(null);
        assertUnauthorized("");
        assertUnauthorized("   ");
    }

    @Test
    void rejectsMissingTimestampOrV1() {
        assertUnauthorized("v1=" + VALID_HEX);
        assertUnauthorized("t=1734960000");
        assertUnauthorized("v0=" + VALID_HEX);
    }

    @Test
    void rejectsMalformedSegmentsAndDuplicates() {
        assertUnauthorized("t=1734960000,,v1=" + VALID_HEX);
        assertUnauthorized(",t=1734960000,v1=" + VALID_HEX);
        assertUnauthorized("t=1734960000,v1=" + VALID_HEX + ",");
        assertUnauthorized("t=1734960000,invalid");
        assertUnauthorized("t=,v1=" + VALID_HEX);
        assertUnauthorized("t=1734960000,v1=");
        assertUnauthorized("=1734960000,v1=" + VALID_HEX);
        assertUnauthorized("t=1734960000,t=1734960001,v1=" + VALID_HEX);
        assertUnauthorized("t=1734960000,v1=" + VALID_HEX + ",v1=" + VALID_HEX);
    }

    @Test
    void rejectsInvalidTimestampAndInvalidV1Hex() {
        assertUnauthorized("t=-1,v1=" + VALID_HEX);
        assertUnauthorized("t=+1734960000,v1=" + VALID_HEX);
        assertUnauthorized("t=abc,v1=" + VALID_HEX);
        assertUnauthorized("t=99999999999999999999999,v1=" + VALID_HEX);
        assertUnauthorized("t=1734960000,v1=short");
        assertUnauthorized("t=1734960000,v1=" + VALID_HEX.substring(0, 63) + "g");
    }

    private void assertUnauthorized(String header) {
        assertThatThrownBy(() -> parser.parse(header))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getStatus())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
