package mn.police.assistant.auth;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The codes against RFC 6238's own test values, and what is accepted as a typed code. */
class TotpTest {

    /** RFC 6238 appendix B, SHA1: the key is the ASCII of "12345678901234567890". */
    static final byte[] RFC_KEY = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    static final String RFC_SECRET = Totp.base32(RFC_KEY);

    @Test
    void theCodesAreRfc6238s() {
        // The RFC's codes have eight digits; an app shows their last six.
        assertThat(Totp.code(RFC_KEY, Totp.step(Instant.ofEpochSecond(59)))).isEqualTo("287082");
        assertThat(Totp.code(RFC_KEY, Totp.step(Instant.ofEpochSecond(1111111109)))).isEqualTo("081804");
        assertThat(Totp.code(RFC_KEY, Totp.step(Instant.ofEpochSecond(1111111111)))).isEqualTo("050471");
        assertThat(Totp.code(RFC_KEY, Totp.step(Instant.ofEpochSecond(1234567890)))).isEqualTo("005924");
        assertThat(Totp.code(RFC_KEY, Totp.step(Instant.ofEpochSecond(2000000000)))).isEqualTo("279037");
        assertThat(Totp.code(RFC_SECRET, Totp.step(Instant.ofEpochSecond(20000000000L)))).isEqualTo("353130");
    }

    @Test
    void base32IsWhatTheAppsRead() {
        assertThat(RFC_SECRET).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(Totp.base32Decode(RFC_SECRET)).isEqualTo(RFC_KEY);
        assertThat(Totp.base32Decode("gezd gnbv gy3t qojq gezd gnbv gy3t qojq")).isEqualTo(RFC_KEY);
        String secret = Totp.newSecret();
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(Totp.base32Decode(secret)).hasSize(Totp.SECRET_BYTES);
        assertThat(Totp.newSecret()).isNotEqualTo(secret);
        assertThatThrownBy(() -> Totp.base32Decode("not-base32!")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCodeIsGoodForItsStepAndOneEitherSide() {
        Instant now = Instant.ofEpochSecond(1111111111);
        long step = Totp.step(now);
        assertThat(Totp.match(RFC_SECRET, "050471", now)).isEqualTo(step);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, step - 1), now)).isEqualTo(step - 1);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, step + 1), now)).isEqualTo(step + 1);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, step - 2), now)).isEqualTo(-1);
        assertThat(Totp.match(RFC_SECRET, Totp.code(RFC_SECRET, step + 2), now)).isEqualTo(-1);
    }

    @Test
    void aTypedCodeMayHaveSpacesButNothingElse() {
        Instant now = Instant.ofEpochSecond(1111111111);
        assertThat(Totp.match(RFC_SECRET, " 050 471 ", now)).isPositive();
        assertThat(Totp.match(RFC_SECRET, "050-471", now)).isPositive();
        for (String typed : new String[]{null, "", "05047", "0504711", "05o471", "５０４７１", "050471\n1"}) {
            assertThat(Totp.match(RFC_SECRET, typed, now)).as(String.valueOf(typed)).isEqualTo(-1);
        }
    }

    @Test
    void theAddressNamesTheIssuerAndTheAccount() {
        assertThat(Totp.uri("Замын хөдөлгөөний туслах", "bat", "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"))
                .isEqualTo("otpauth://totp/%D0%97%D0%B0%D0%BC%D1%8B%D0%BD%20%D1%85%D3%A9%D0%B4%D3%A9%D0%BB%D0%B3%D3%A9%D3%A9%D0%BD%D0%B8%D0%B9%20%D1%82%D1%83%D1%81%D0%BB%D0%B0%D1%85:bat"
                        + "?secret=ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
                        + "&issuer=%D0%97%D0%B0%D0%BC%D1%8B%D0%BD%20%D1%85%D3%A9%D0%B4%D3%A9%D0%BB%D0%B3%D3%A9%D3%A9%D0%BD%D0%B8%D0%B9%20%D1%82%D1%83%D1%81%D0%BB%D0%B0%D1%85"
                        + "&algorithm=SHA1&digits=6&period=30");
    }
}
