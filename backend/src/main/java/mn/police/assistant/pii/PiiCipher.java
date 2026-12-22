package mn.police.assistant.pii;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Encrypts what citizens write before it is stored (qa_log, 008_admin.sql).
 *
 * <p>AES-256-GCM with a random 96-bit nonce per value. Stored form: one
 * version byte, the nonce, then ciphertext and tag. The column name is bound
 * in as associated data, so a question's ciphertext does not decrypt as an
 * answer, or the other way round.
 *
 * <p>One master key, from the environment (APP_PII_KEY, 32 bytes in base64),
 * never from the database. Two keys are derived from it with HMAC-SHA256, one
 * to encrypt and one to hash client addresses, so neither use weakens the
 * other. Each row records the key id it was written with; the key itself
 * stays out of the database and out of the repository.
 */
public final class PiiCipher {

    private static final byte VERSION = 1;
    private static final int NONCE = 12;
    private static final int TAG_BITS = 128;

    private final String keyId;
    private final SecretKeySpec encKey;
    private final byte[] hashKey;
    private final SecureRandom random = new SecureRandom();

    public PiiCipher(String keyId, byte[] masterKey) {
        if (masterKey == null || masterKey.length != 32) {
            throw new IllegalArgumentException("APP_PII_KEY must be 32 bytes, base64-encoded");
        }
        if (keyId == null || keyId.isBlank()) throw new IllegalArgumentException("key id is empty");
        this.keyId = keyId;
        this.encKey = new SecretKeySpec(derive(masterKey, "qa_log.encrypt.v1"), "AES");
        this.hashKey = derive(masterKey, "qa_log.client.v1");
    }

    /** From the base64 text of APP_PII_KEY. */
    public static PiiCipher fromBase64(String keyId, String base64) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("APP_PII_KEY is not base64", e);
        }
        return new PiiCipher(keyId, key);
    }

    public String keyId() { return keyId; }

    public byte[] encrypt(String plaintext, String column) {
        byte[] nonce = new byte[NONCE];
        random.nextBytes(nonce);
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, encKey, new GCMParameterSpec(TAG_BITS, nonce));
            c.updateAAD(column.getBytes(StandardCharsets.UTF_8));
            byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + NONCE + ct.length).put(VERSION).put(nonce).put(ct).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("encryption failed", e);
        }
    }

    /** @throws IllegalArgumentException when the value was altered, or is for another column or key */
    public String decrypt(byte[] stored, String column) {
        if (stored == null || stored.length < 1 + NONCE + TAG_BITS / 8 || stored[0] != VERSION) {
            throw new IllegalArgumentException("not a value this cipher wrote");
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, encKey, new GCMParameterSpec(TAG_BITS, stored, 1, NONCE));
            c.updateAAD(column.getBytes(StandardCharsets.UTF_8));
            byte[] pt = c.doFinal(stored, 1 + NONCE, stored.length - 1 - NONCE);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("cannot decrypt: altered, or another key or column", e);
        }
    }

    /**
     * A keyed hash of a client address: the same source shows as the same
     * value, and without the key the address cannot be found by trying them
     * all, as it could from a plain hash of 2^32 IPv4 addresses.
     */
    public String clientHash(String address) {
        if (address == null || address.isBlank()) return null;
        return HexFormat.of().formatHex(Arrays.copyOf(hmac(hashKey, address.strip()), 16));
    }

    private static byte[] derive(byte[] master, String purpose) {
        return hmac(master, purpose);
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
