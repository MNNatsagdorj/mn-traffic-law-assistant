package mn.police.assistant.auth;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Every statement on the staff's second sign-in factor (staff_totp,
 * 009_second_factor.sql). Setting one up and resetting one go through the
 * migration's functions, which check who may and record it in account_event;
 * the backend's role can otherwise only read a factor and move its last step.
 */
@Repository
public class SecondFactorRepository {

    /** {@code lastStep}: the newest 30-second step a code was used for. */
    public record Factor(String secret, OffsetDateTime enabledAt, long lastStep) {}

    private final JdbcClient jdbc;

    public SecondFactorRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<Factor> find(String username) {
        return jdbc.sql("SELECT secret, enabled_at, last_step FROM staff_totp WHERE username = :u")
                .param("u", username)
                .query((rs, n) -> new Factor(rs.getString(1), rs.getObject(2, OffsetDateTime.class), rs.getLong(3)))
                .optional();
    }

    /**
     * Stores the account's first factor, with the step of the code that
     * proved it. Fails when the account already has one or is not active.
     */
    public OffsetDateTime enroll(String username, String secret, long step) {
        return jdbc.sql("SELECT enroll_second_factor(:u, :s, :step)")
                .param("u", username).param("s", secret).param("step", step)
                .query(OffsetDateTime.class).single();
    }

    /**
     * Uses up the code of {@code step}: false when that step or a later one
     * was already used, so one code signs in once.
     */
    public boolean use(String username, long step) {
        return jdbc.sql("UPDATE staff_totp SET last_step = :step WHERE username = :u AND last_step < :step")
                .param("step", step).param("u", username).update() == 1;
    }

    /** A super-admin removes another account's factor. False when it had none. */
    public boolean reset(String actor, String username) {
        return Boolean.TRUE.equals(jdbc.sql("SELECT reset_second_factor(:a, :u)")
                .param("a", actor).param("u", username)
                .query(Boolean.class).single());
    }
}
