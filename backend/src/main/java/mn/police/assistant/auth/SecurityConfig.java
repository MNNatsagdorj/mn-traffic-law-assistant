package mn.police.assistant.auth;

import mn.police.assistant.web.RateCounter;
import mn.police.assistant.web.RateLimitFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

import java.util.Locale;

/**
 * Who may call what. The backend serves two separate sites and nothing else:
 * the citizen site (/api/chat and reading /api/laws, no login) and the admin
 * site (/api/auth, /api/review, /api/admin, staff accounts). Any other path
 * is refused.
 *
 * <p>Staff sign in through /api/auth/login (AuthController) into a session
 * that lives in redis (spring-session), so several backend instances can
 * share it. The session cookie is HttpOnly and SameSite=Strict; the admin
 * site reaches the API through its own origin (the Vite dev proxy locally, a
 * reverse proxy in production), so no CORS is configured or needed. Every
 * POST but /api/chat carries a CSRF token from /api/auth/me.
 *
 * <p>Accounts are rows of {@code reviewer} (005, 008) with one role each:
 * {@code qa} (developer QA) and {@code official} (legal sign-off) work the
 * review desk; {@code superadmin} manages those accounts and is the only one
 * who reads citizens' questions. A super-admin does not review: approving a
 * row is what lets the chat serve it (app.review.gate=true), and that stays
 * with the two review roles.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    public static final String ROLE_QA = "QA";
    public static final String ROLE_OFFICIAL = "OFFICIAL";
    public static final String ROLE_SUPERADMIN = "SUPERADMIN";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            CsrfTokenRepository csrfTokens,
                                            SecurityContextRepository contexts,
                                            UserDetailsService reviewers,
                                            RateCounter counter,
                                            @Value("${app.rate-limit.chat-per-minute:20}") int chatPerMinute)
            throws Exception {
        http
            .authorizeHttpRequests(a -> a
                    .requestMatchers("/api/review/**").hasAnyRole(ROLE_QA, ROLE_OFFICIAL)
                    .requestMatchers("/api/admin/**").hasRole(ROLE_SUPERADMIN)
                    .requestMatchers("/api/auth/password").authenticated()
                    .requestMatchers("/api/auth/**", "/api/chat", "/api/chat/**", "/error").permitAll()
                    // the citizen site names and links the laws an answer cites
                    .requestMatchers(HttpMethod.GET, "/api/laws").permitAll()
                    // and shows the traffic rules and the fines in full
                    .requestMatchers(HttpMethod.GET, "/api/rules", "/api/fines").permitAll()
                    // exists only where springdoc.api-docs.enabled (profile local)
                    .requestMatchers("/v3/api-docs", "/v3/api-docs/**").permitAll()
                    .anyRequest().denyAll())
            // Public endpoints accept no credentials, so there is nothing for
            // a forged request to borrow.
            .csrf(c -> c.csrfTokenRepository(csrfTokens)
                    .ignoringRequestMatchers("/api/chat", "/api/chat/**"))
            .securityContext(c -> c.securityContextRepository(contexts))
            // Questions per client address, before anything else is done for them.
            .addFilterBefore(new RateLimitFilter(counter, chatPerMinute), SecurityContextHolderFilter.class)
            // A session whose account was disabled, or got a new role or
            // password since, is ended before its request is authorized.
            .addFilterAfter(new StaleSessionFilter(reviewers), SecurityContextHolderFilter.class)
            // An API: 401 without a WWW-Authenticate challenge, so no browser
            // login dialog, and no redirects to a login page.
            .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .requestCache(AbstractHttpConfigurer::disable);
        return http.build();
    }

    /** Shared with AuthController, which rotates the token at sign-in. */
    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        return new HttpSessionCsrfTokenRepository();
    }

    /** Shared with AuthController, which saves the context at sign-in. */
    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    /** Public for the DB tests, which sign in as the backend's own DB role. */
    @Bean
    public UserDetailsService reviewers(ReviewerRepository accounts) {
        return username -> accounts.findActive(normalize(username))
                .orElseThrow(() -> new UsernameNotFoundException("no active reviewer"));
    }

    /** Usernames are stored lower-case (005's CHECK); sign-in ignores case and spaces. */
    static String normalize(String username) {
        return username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
    }

    @Bean
    AuthenticationManager authenticationManager(UserDetailsService reviewers, PasswordEncoder passwords) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(passwords);
        provider.setUserDetailsService(reviewers);
        return new ProviderManager(provider);
    }

    /** pgcrypto's crypt(pw, gen_salt('bf')) writes $2a$ bcrypt, which this reads. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
