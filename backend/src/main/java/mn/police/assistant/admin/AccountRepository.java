package mn.police.assistant.admin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Every statement on the staff accounts (reviewer, 005 and 008). Every write names the account
 * making it in changed_by; the trigger log_account_event() turns that into an
 * account_event row and refuses what the backend's role may not do (create or
 * change a super-admin, change another account unless a super-admin, change
 * anything of one's own but the password). The controllers check the same
 * rules first, for a message; the trigger is what holds.
 */
@Repository
public class AccountRepository {

    /** {@code secondFactorSince}: when its second sign-in factor was set up; null until it is (009). */
    public record Account(String username, String displayName, String role,
                          OffsetDateTime createdAt, OffsetDateTime disabledAt, OffsetDateTime secondFactorSince) {}

    /**
     * @param actorName the actor's display name; null when the change was made
     *                  in the database (source {@code db}), where the actor is a DB role
     * @param detail    created: role, display_name; renamed and role_changed: from, to
     */
    public record AccountEvent(long id, OffsetDateTime at, String username, String event, String source,
                               String actor, String actorName, Map<String, String> detail) {}

    private static final TypeReference<Map<String, String>> DETAIL = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json = new ObjectMapper();

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Active accounts first, then by role and name. */
    public List<Account> list() {
        return jdbc.sql("""
                        SELECT r.username, r.display_name, r.role, r.created_at, r.disabled_at,
                               t.enabled_at AS second_factor_since
                        FROM reviewer r LEFT JOIN staff_totp t ON t.username = r.username
                        ORDER BY r.disabled_at IS NOT NULL, r.role, r.username
                        """)
                .query(Account.class).list();
    }

    public Optional<Account> find(String username) {
        return jdbc.sql("""
                        SELECT r.username, r.display_name, r.role, r.created_at, r.disabled_at,
                               t.enabled_at AS second_factor_since
                        FROM reviewer r LEFT JOIN staff_totp t ON t.username = r.username
                        WHERE r.username = :u
                        """)
                .param("u", username).query(Account.class).optional();
    }

    public void create(String actor, String username, String displayName, String role, String passwordHash) {
        jdbc.sql("""
                        INSERT INTO reviewer (username, display_name, role, password_hash, changed_by)
                        VALUES (:u, :n, :r, :h, :actor)
                        """)
                .param("u", username).param("n", displayName).param("r", role).param("h", passwordHash)
                .param("actor", actor).update();
    }

    /** A null leaves that field as it is. */
    public void change(String actor, String username, String displayName, String role) {
        jdbc.sql("""
                        UPDATE reviewer SET display_name = coalesce(:n, display_name),
                                            role = coalesce(:r, role), changed_by = :actor
                        WHERE username = :u
                        """)
                .param("n", displayName).param("r", role).param("u", username).param("actor", actor).update();
    }

    /** @return false when there is no active account by that name */
    public boolean setPassword(String actor, String username, String passwordHash) {
        return jdbc.sql("""
                        UPDATE reviewer SET password_hash = :h, changed_by = :actor
                        WHERE username = :u AND disabled_at IS NULL
                        """)
                .param("h", passwordHash).param("u", username).param("actor", actor).update() == 1;
    }

    public void setDisabled(String actor, String username, boolean disabled) {
        jdbc.sql(disabled
                        ? "UPDATE reviewer SET disabled_at = now(), changed_by = :actor WHERE username = :u AND disabled_at IS NULL"
                        : "UPDATE reviewer SET disabled_at = NULL, changed_by = :actor WHERE username = :u AND disabled_at IS NOT NULL")
                .param("u", username).param("actor", actor).update();
    }

    /** Newest first, older than {@code before} when given. */
    public List<AccountEvent> events(String username, Long before, int limit) {
        return jdbc.sql("""
                        SELECT e.id, e.at, e.username, e.event, e.source, e.actor, r.display_name AS actor_name,
                               e.detail::text AS detail
                        FROM account_event e LEFT JOIN reviewer r ON r.username = e.actor AND e.source = 'admin'
                        WHERE (CAST(:u AS text) IS NULL OR e.username = :u)
                          AND (CAST(:before AS bigint) IS NULL OR e.id < :before)
                        ORDER BY e.id DESC LIMIT :limit
                        """)
                .param("u", username).param("before", before).param("limit", limit)
                .query((rs, n) -> new AccountEvent(rs.getLong("id"), rs.getObject("at", OffsetDateTime.class),
                        rs.getString("username"), rs.getString("event"), rs.getString("source"),
                        rs.getString("actor"), rs.getString("actor_name"), detail(rs.getString("detail"))))
                .list();
    }

    private Map<String, String> detail(String text) {
        try {
            return json.readValue(text, DETAIL);
        } catch (Exception e) {
            return Map.of();
        }
    }
}
