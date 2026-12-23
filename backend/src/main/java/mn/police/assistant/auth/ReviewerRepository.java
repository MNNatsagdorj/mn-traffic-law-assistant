package mn.police.assistant.auth;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Optional;

/** Staff accounts: rows of {@code reviewer} (005_reviewers.sql) and their second factor (009). */
@Repository
public class ReviewerRepository {

    private final JdbcClient jdbc;

    public ReviewerRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** The account with this username, as stored (lower-case), unless it is disabled. */
    public Optional<StaffUser> findActive(String username) {
        return jdbc.sql("""
                        SELECT r.username, r.password_hash, r.role, r.display_name, t.enabled_at
                        FROM reviewer r LEFT JOIN staff_totp t ON t.username = r.username
                        WHERE r.username = :u AND r.disabled_at IS NULL
                        """)
                .param("u", username)
                .query((rs, n) -> {
                    OffsetDateTime since = rs.getObject("enabled_at", OffsetDateTime.class);
                    return new StaffUser(
                            rs.getString("username"),
                            rs.getString("password_hash"),
                            rs.getString("role"),
                            rs.getString("display_name"),
                            since == null ? null : since.toInstant());
                })
                .optional();
    }
}
