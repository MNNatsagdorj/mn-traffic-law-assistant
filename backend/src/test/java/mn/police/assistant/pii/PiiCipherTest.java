package mn.police.assistant.pii;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PiiCipherTest {

    static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
    static final String OTHER = Base64.getEncoder().encodeToString("another key, also 32 bytes long!".getBytes());
    static final String QUESTION = "Миний машин УБА-1234 улсын дугаартай, ГА99010112 регистрийн дугаартай хүн мөргөсөн.";

    final PiiCipher cipher = PiiCipher.fromBase64("k1", KEY);

    @Test
    void readsBackWhatItWrote() {
        byte[] stored = cipher.encrypt(QUESTION, "qa_log.question");
        assertThat(cipher.decrypt(stored, "qa_log.question")).isEqualTo(QUESTION);
    }

    @Test
    void theStoredValueHoldsNoPlainText() {
        byte[] stored = cipher.encrypt(QUESTION, "qa_log.question");
        String asText = new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertThat(asText).doesNotContain("УБА").doesNotContain("1234");
        assertThat(new String(stored, java.nio.charset.StandardCharsets.UTF_8)).doesNotContain("УБА-1234");
    }

    @Test
    void theSameTextEncryptsDifferentlyEachTime() {
        assertThat(cipher.encrypt(QUESTION, "qa_log.question"))
                .isNotEqualTo(cipher.encrypt(QUESTION, "qa_log.question"));
    }

    @Test
    void aQuestionDoesNotDecryptAsAnAnswer() {
        byte[] stored = cipher.encrypt(QUESTION, "qa_log.question");
        assertThatThrownBy(() -> cipher.decrypt(stored, "qa_log.answer"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anAlteredValueIsRefused() {
        byte[] stored = cipher.encrypt(QUESTION, "qa_log.question");
        stored[stored.length - 20] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(stored, "qa_log.question"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anotherKeyCannotRead() {
        byte[] stored = cipher.encrypt(QUESTION, "qa_log.question");
        assertThatThrownBy(() -> PiiCipher.fromBase64("k2", OTHER).decrypt(stored, "qa_log.question"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theClientHashIsStableKeyedAndShort() {
        String h = cipher.clientHash("203.0.113.7");
        assertThat(h).hasSize(32).isEqualTo(cipher.clientHash(" 203.0.113.7 "));
        assertThat(h).isNotEqualTo(cipher.clientHash("203.0.113.8"));
        assertThat(h).isNotEqualTo(PiiCipher.fromBase64("k2", OTHER).clientHash("203.0.113.7"));
        assertThat(cipher.clientHash(null)).isNull();
    }

    @Test
    void aKeyOfTheWrongSizeOrNotBase64IsRefusedAtStartup() {
        assertThatThrownBy(() -> PiiCipher.fromBase64("k1", Base64.getEncoder().encodeToString(new byte[16])))
                .hasMessageContaining("32 bytes");
        assertThatThrownBy(() -> PiiCipher.fromBase64("k1", "not base64 at all!"))
                .hasMessageContaining("base64");
    }

    @Test
    void keysReadOldRowsAndWriteWithTheCurrentOne() {
        PiiKeys keys = new PiiKeys(OTHER, "k2", "k1:" + KEY);
        assertThat(keys.current()).get().extracting(PiiCipher::keyId).isEqualTo("k2");
        byte[] old = cipher.encrypt(QUESTION, "qa_log.question");
        assertThat(keys.forId("k1").orElseThrow().decrypt(old, "qa_log.question")).isEqualTo(QUESTION);
        assertThat(keys.forId("k0")).isEmpty();
        assertThat(new PiiKeys("", "k1", "").current()).isEmpty();
    }
}
