package mn.police.assistant.auth;

import mn.police.assistant.web.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * The rule for a new password, and its hash. At least 12 characters: the
 * desk's accounts approve fines, and super-admins read citizens' questions.
 * At most 72 bytes, bcrypt's limit (a Cyrillic letter takes two).
 */
@Component
public class Passwords {

    public static final int MIN_CHARS = 12;
    static final int MAX_BYTES = 72;
    public static final String TOO_SHORT = "Нууц үг дор хаяж 12 тэмдэгт байна.";
    public static final String TOO_LONG = "Нууц үг хэт урт байна (латинаар 72, кириллээр 36 тэмдэгт хүртэл).";

    private final PasswordEncoder encoder;

    public Passwords(PasswordEncoder encoder) {
        this.encoder = encoder;
    }

    /** @throws ApiException 400 when the password breaks the rule */
    public String hash(String password) {
        if (password == null || password.codePointCount(0, password.length()) < MIN_CHARS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, TOO_SHORT);
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, TOO_LONG);
        }
        return encoder.encode(password);
    }

    public boolean matches(String password, String hash) {
        return password != null && hash != null && encoder.matches(password, hash);
    }
}
