package mn.police.assistant.auth;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/** Staff accounts: rows of {@code reviewer} (005_reviewers.sql). */
@Repository
public class ReviewerRepository {

    private final JdbcClient jdbc;

    public ReviewerRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** The account with this username, as stored (lower-case), unless it is disabled. */
    public Optional<StaffUser> findActive(String username) {
        return jdbc.sql("""
                        SELECT username, password_hash, role, display_name FROM reviewer
                        WHERE username = :u AND disabled_at IS NULL
                        """)
                .param("u", username)
                .query((rs, n) -> new StaffUser(
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("role"),
                        rs.getString("display_name")))
                .optional();
    }
}
