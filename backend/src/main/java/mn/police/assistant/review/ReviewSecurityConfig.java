package mn.police.assistant.review;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

import java.util.Locale;

/**
 * Locks the review desk and nothing else.
 *
 * <p>Approving a row is what lets calculatePenalty / getDeadlines serve it
 * (app.review.gate=true), so the desk needs to know who is approving and
 * whether they may. Accounts live in the {@code reviewer} table
 * (005_reviewers.sql) with one role each: {@code qa} (developer) or
 * {@code official} (police official). /api/chat stays public: citizens do not
 * log in.
 *
 * <p>HTTP Basic, because the desk is a single static page used by a handful of
 * people and the browser's own login dialog needs no page of ours. Serve it
 * over HTTPS only. POSTs carry a CSRF token that the page fetches from
 * /api/review/me, since a browser replays cached Basic credentials on a
 * forged cross-site request.
 */
@Configuration
@EnableWebSecurity
public class ReviewSecurityConfig {

    static final String ROLE_QA = "QA";
    static final String ROLE_OFFICIAL = "OFFICIAL";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            .authorizeHttpRequests(a -> a
                    .requestMatchers("/review.html", "/api/review/**")
                    .hasAnyRole(ROLE_QA, ROLE_OFFICIAL)
                    .anyRequest().permitAll())
            .httpBasic(b -> b.realmName("review"))
            // Public endpoints accept no credentials, so there is nothing for
            // a forged request to borrow.
            .csrf(c -> c.ignoringRequestMatchers("/api/chat", "/api/chat/**"));
        return http.build();
    }

    @Bean
    UserDetailsService reviewers(JdbcClient jdbc) {
        return username -> jdbc.sql("""
                        SELECT username, password_hash, role FROM reviewer
                        WHERE username = :u AND disabled_at IS NULL
                        """)
                .param("u", username == null ? "" : username.strip().toLowerCase(Locale.ROOT))
                .query((rs, n) -> User.withUsername(rs.getString("username"))
                        .password(rs.getString("password_hash"))
                        .roles(rs.getString("role").toUpperCase(Locale.ROOT))
                        .build())
                .optional()
                .orElseThrow(() -> new UsernameNotFoundException("no active reviewer"));
    }

    /** pgcrypto's crypt(pw, gen_salt('bf')) writes $2a$ bcrypt, which this reads. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
