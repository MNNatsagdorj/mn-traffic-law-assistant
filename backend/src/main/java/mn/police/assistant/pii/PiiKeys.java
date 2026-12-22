package mn.police.assistant.pii;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The question log's keys, from the environment only:
 *
 * <pre>
 *   APP_PII_KEY       32 random bytes, base64:  openssl rand -base64 32
 *   APP_PII_KEY_ID    a name for it, stored on every row (default k1)
 *   APP_PII_OLD_KEYS  earlier keys still needed to read older rows:
 *                     id:base64,id:base64
 * </pre>
 *
 * Without APP_PII_KEY nothing is logged and nothing can be read. A lost key
 * makes the rows it wrote unreadable: keep a copy where the database backups
 * are not.
 */
@Component
public class PiiKeys {

    private static final Logger log = LoggerFactory.getLogger(PiiKeys.class);

    private final PiiCipher current;
    private final Map<String, PiiCipher> byId = new HashMap<>();

    public PiiKeys(@Value("${app.pii.key:}") String key,
                   @Value("${app.pii.key-id:k1}") String keyId,
                   @Value("${app.pii.old-keys:}") String oldKeys) {
        if (key == null || key.isBlank()) {
            current = null;
            log.warn("APP_PII_KEY is not set: citizens' questions are not logged, and none can be read");
        } else {
            current = PiiCipher.fromBase64(keyId.strip(), key);
            byId.put(current.keyId(), current);
        }
        if (oldKeys != null) {
            for (String entry : oldKeys.split(",")) {
                if (entry.isBlank()) continue;
                int colon = entry.indexOf(':');
                if (colon < 1) throw new IllegalArgumentException("APP_PII_OLD_KEYS: expected id:base64");
                PiiCipher old = PiiCipher.fromBase64(entry.substring(0, colon).strip(), entry.substring(colon + 1));
                byId.putIfAbsent(old.keyId(), old);
            }
        }
    }

    /** The key new rows are written with; empty when the log is off. */
    public Optional<PiiCipher> current() { return Optional.ofNullable(current); }

    /** The key a row was written with. */
    public Optional<PiiCipher> forId(String keyId) { return Optional.ofNullable(byId.get(keyId)); }
}
