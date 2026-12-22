package mn.police.assistant.auth;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * A signed-in staff account: a {@code reviewer} row. Kept in the session
 * (redis, Java serialization), so it carries what /api/auth/me shows without
 * a query per request; a changed display name shows at the next sign-in.
 *
 * <p>The password itself is erased after sign-in. What stays is a stamp of
 * its hash, so {@link StaleSessionFilter} can tell that the password changed
 * since, without the session holding anything a password could be guessed
 * from.
 */
public class StaffUser extends User {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String role;
    private final String displayName;
    private final String passwordStamp;

    public StaffUser(String username, String passwordHash, String role, String displayName) {
        super(username, passwordHash,
                List.of(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase(Locale.ROOT))));
        this.role = role;
        this.displayName = displayName;
        this.passwordStamp = stamp(passwordHash);
    }

    /** {@code qa}, {@code official} or {@code superadmin}, as stored. */
    public String getRole() { return role; }

    public String getDisplayName() { return displayName; }

    /** Changes whenever the password does. Null in sessions made before it existed. */
    public String getPasswordStamp() { return passwordStamp; }

    static String stamp(String passwordHash) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(passwordHash.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
