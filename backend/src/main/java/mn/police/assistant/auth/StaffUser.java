package mn.police.assistant.auth;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.io.Serial;
import java.util.List;
import java.util.Locale;

/**
 * A signed-in staff account: a {@code reviewer} row. Kept in the session
 * (redis, Java serialization), so it carries what /api/auth/me shows without
 * a query per request; a changed display name shows at the next sign-in.
 */
public class StaffUser extends User {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String role;
    private final String displayName;

    public StaffUser(String username, String passwordHash, String role, String displayName) {
        super(username, passwordHash,
                List.of(new SimpleGrantedAuthority("ROLE_" + role.toUpperCase(Locale.ROOT))));
        this.role = role;
        this.displayName = displayName;
    }

    /** {@code qa} or {@code official}, as stored. */
    public String getRole() { return role; }

    public String getDisplayName() { return displayName; }
}
