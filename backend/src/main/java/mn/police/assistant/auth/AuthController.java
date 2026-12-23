package mn.police.assistant.auth;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import mn.police.assistant.admin.AccountRepository;
import mn.police.assistant.auth.SecondFactorRepository.Factor;
import mn.police.assistant.web.ApiError;
import mn.police.assistant.web.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Staff sign-in for the admin site.
 *
 * <p>The site first reads /me: signed in or not, it gets the CSRF token every
 * POST must carry, sign-in included. After sign-in or sign-out it reads /me
 * again, because both change the session and its token.
 *
 * <p>Sign-in takes two steps. /login checks the password and keeps the
 * half-done sign-in in the session for five minutes; /second-factor checks a
 * code from the account's authenticator app and only then signs the session
 * in. An account without a factor gets a new secret from /login, and the
 * first code from it stores it (009_second_factor.sql). Every account has
 * one: there is no switch to sign in on a password alone.
 *
 * <p>Sign-in failures are counted per name and address ({@link LoginThrottle}),
 * wrong codes also per account; past a limit the answer is 429 and nothing is
 * checked.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    static final String BAD_CREDENTIALS = "Нэвтрэх нэр эсвэл нууц үг буруу байна.";
    static final String WRONG_CURRENT = "Одоогийн нууц үг буруу байна.";
    static final String SAME_PASSWORD = "Шинэ нууц үг одоогийнхоос өөр байх ёстой.";
    static final String WRONG_CODE = "Код буруу байна. Аппын одоо харуулж буй 6 оронтой кодыг оруулна уу.";
    static final String START_AGAIN = "Нэвтрэх хугацаа дууссан. Нэвтрэх нэр, нууц үгээ дахин оруулна уу.";

    /** How long a right password waits for its code. */
    static final Duration PENDING_FOR = Duration.ofMinutes(5);
    static final String PENDING = AuthController.class.getName() + ".pending";

    /**
     * A sign-in whose password was right and whose code has not come yet.
     * {@code newSecret} is set when the account has no factor: the secret
     * shown for setting one up, stored only once a code from it is right.
     */
    record PendingSignIn(String username, String passwordStamp, String newSecret, Instant startedAt)
            implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    private final AuthenticationManager authentication;
    private final SecurityContextRepository contexts;
    private final CsrfTokenRepository csrfTokens;
    private final LoginThrottle throttle;
    private final UserDetailsService reviewers;
    private final Passwords passwords;
    private final AccountRepository accounts;
    private final SecondFactorRepository factors;
    private final String issuer;

    public AuthController(AuthenticationManager authentication, SecurityContextRepository contexts,
                          CsrfTokenRepository csrfTokens, LoginThrottle throttle, UserDetailsService reviewers,
                          Passwords passwords, AccountRepository accounts, SecondFactorRepository factors,
                          @Value("${app.second-factor.issuer:Замын хөдөлгөөний туслах}") String issuer) {
        this.authentication = authentication;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
        this.throttle = throttle;
        this.reviewers = reviewers;
        this.passwords = passwords;
        this.accounts = accounts;
        this.factors = factors;
        this.issuer = issuer;
    }

    /**
     * @param role  {@code qa}, {@code official} or {@code superadmin}; null when not signed in
     * @param stage the review stage: {@code qa} (developer QA) or {@code legal}
     *              (official's sign-off); null when not signed in, and for a
     *              super-admin, who does not review
     */
    public record Me(boolean authenticated, String username, String displayName, String role, String stage,
                     String csrfHeader, String csrfToken) {}

    public record Login(String username, String password) {}

    /**
     * What the second step needs. {@code next}: {@code code} when the account
     * has a factor; {@code setup} when it has none, with the new secret as
     * text and as the otpauth:// address for the QR code.
     */
    public record LoginStep(String next, String secret, String otpauthUri) {}

    public record SecondFactor(String code) {}

    public record PasswordChange(String current, String next) {}

    @GetMapping("/me")
    public Me me(@Parameter(hidden = true) Authentication auth, @Parameter(hidden = true) CsrfToken csrf) {
        if (auth == null || !auth.isAuthenticated()) {
            return new Me(false, null, null, null, null, csrf.getHeaderName(), csrf.getToken());
        }
        String role = null, displayName = auth.getName();
        if (auth.getPrincipal() instanceof StaffUser u) {
            role = u.getRole();
            displayName = u.getDisplayName();
        }
        String stage = has(auth, SecurityConfig.ROLE_OFFICIAL) ? "legal" : has(auth, SecurityConfig.ROLE_QA) ? "qa" : null;
        return new Me(true, auth.getName(), displayName, role, stage, csrf.getHeaderName(), csrf.getToken());
    }

    private static boolean has(Authentication auth, String role) {
        return auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_" + role));
    }

    /**
     * The password: 200 with the second step, or 401 with the same message
     * for a wrong name and a wrong password. Nothing is signed in yet.
     */
    @PostMapping("/login")
    @ApiResponse(responseCode = "200", description = "Password right; send a code to /second-factor within five minutes",
            content = @Content(schema = @Schema(implementation = LoginStep.class)))
    @ApiResponse(responseCode = "401", description = "Wrong name or password",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "Missing or stale CSRF token")
    @ApiResponse(responseCode = "429", description = "Too many failures from this address; Retry-After says when to retry",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<?> login(@RequestBody Login body, HttpServletRequest request,
                                   HttpServletResponse response) {
        String username = SecurityConfig.normalize(body.username());
        String address = request.getRemoteAddr();
        if (throttle.blocked(username, address)) return tooMany();
        Authentication auth;
        try {
            auth = authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(
                    username, body.password() == null ? "" : body.password()));
        } catch (AuthenticationException e) {
            throttle.failed(username, address);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ApiError(BAD_CREDENTIALS));
        }
        // The failure counts stay until the code is right: a right password
        // must not buy more guesses at the code.
        StaffUser account = (StaffUser) auth.getPrincipal();
        boolean enrolled = factors.find(account.getUsername()).isPresent();
        String secret = enrolled ? null : Totp.newSecret();

        // Whatever this session held before is dropped (a signed-in account
        // signing in again is signed out first), with a new id and token.
        SecurityContextHolder.clearContext();
        contexts.saveContext(SecurityContextHolder.createEmptyContext(), request, response);
        HttpSession session = request.getSession(true);
        request.changeSessionId();
        csrfTokens.saveToken(null, request, response);
        session.setAttribute(PENDING, new PendingSignIn(account.getUsername(), account.getPasswordStamp(),
                secret, Instant.now()));
        return ResponseEntity.ok(enrolled
                ? new LoginStep("code", null, null)
                : new LoginStep("setup", secret, Totp.uri(issuer, account.getUsername(), secret)));
    }

    /**
     * The code from the authenticator app, after /login: 204 and signed in.
     * When the account is setting its factor up, a right code stores it.
     */
    @PostMapping("/second-factor")
    @ApiResponse(responseCode = "204", description = "Signed in; read /me again for the new token")
    @ApiResponse(responseCode = "401", description = "Wrong code; another may be tried",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "No password step in the last five minutes, or the account "
            + "changed since: start again with /login",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "Missing or stale CSRF token")
    @ApiResponse(responseCode = "429", description = "Too many wrong codes; Retry-After says when to retry",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<ApiError> secondFactor(@RequestBody SecondFactor body, HttpServletRequest request,
                                                 HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        PendingSignIn pending = session == null ? null
                : session.getAttribute(PENDING) instanceof PendingSignIn p ? p : null;
        if (pending == null || pending.startedAt().plus(PENDING_FOR).isBefore(Instant.now())) {
            if (session != null) session.removeAttribute(PENDING);
            return startAgain();
        }
        String username = pending.username();
        String address = request.getRemoteAddr();
        if (throttle.codeBlocked(username, address)) return tooMany();

        // The account as it is now: still active, the same password.
        Optional<StaffUser> now = current(username);
        if (now.isEmpty() || !now.get().getPasswordStamp().equals(pending.passwordStamp())) {
            session.removeAttribute(PENDING);
            return startAgain();
        }

        if (!codeIsRight(pending, body.code())) {
            throttle.codeFailed(username, address);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ApiError(WRONG_CODE));
        }
        throttle.codeSucceeded(username, address);
        session.removeAttribute(PENDING);

        // Read again: a factor just stored has its date now.
        StaffUser fresh = current(username).orElse(null);
        if (fresh == null || fresh.getSecondFactorSince() == null) {
            return startAgain();
        }
        // A new session id (no fixation) and a new CSRF token for the signed-in session.
        request.changeSessionId();
        csrfTokens.saveToken(null, request, response);
        signIn(UsernamePasswordAuthenticationToken.authenticated(fresh, null, fresh.getAuthorities()),
                request, response);
        return ResponseEntity.noContent().build();
    }

    /**
     * Setting up: the code must come from the secret shown, and then stores
     * it. Otherwise: from the stored secret, and not used before.
     */
    private boolean codeIsRight(PendingSignIn pending, String code) {
        Instant at = Instant.now();
        if (pending.newSecret() != null) {
            long step = Totp.match(pending.newSecret(), code, at);
            if (step < 0) return false;
            try {
                factors.enroll(pending.username(), pending.newSecret(), step);
                return true;
            } catch (DataAccessException e) {
                // Set up meanwhile from another browser: that one stands.
                return false;
            }
        }
        Optional<Factor> factor = factors.find(pending.username());
        if (factor.isEmpty()) return false;
        long step = Totp.match(factor.get().secret(), code, at);
        return step >= 0 && factors.use(pending.username(), step);
    }

    private Optional<StaffUser> current(String username) {
        try {
            return reviewers.loadUserByUsername(username) instanceof StaffUser u ? Optional.of(u) : Optional.empty();
        } catch (UsernameNotFoundException e) {
            return Optional.empty();
        }
    }

    /**
     * One's own password, with the current one. This session stays signed in;
     * the account's other sessions end at their next request.
     */
    @PostMapping("/password")
    @ApiResponse(responseCode = "204", description = "Changed")
    @ApiResponse(responseCode = "400", description = "The current password is wrong, or the new one breaks the rule",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "401", description = "Not signed in")
    @ApiResponse(responseCode = "429", description = "Too many wrong current passwords",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<ApiError> changePassword(@RequestBody PasswordChange body,
                                                   @Parameter(hidden = true) Authentication auth,
                                                   HttpServletRequest request, HttpServletResponse response) {
        String username = auth.getName();
        String address = request.getRemoteAddr();
        if (throttle.blocked(username, address)) return tooMany();
        UserDetails stored = reviewers.loadUserByUsername(username);
        if (!passwords.matches(body.current(), stored.getPassword())) {
            throttle.failed(username, address);
            throw new ApiException(HttpStatus.BAD_REQUEST, WRONG_CURRENT);
        }
        if (body.next() != null && body.next().equals(body.current())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, SAME_PASSWORD);
        }
        String hash = passwords.hash(body.next());
        accounts.setPassword(username, username, hash);
        throttle.succeeded(username, address);

        // Re-sign this session with the new password's stamp, so the
        // stale-session check does not end it too.
        UserDetails fresh = reviewers.loadUserByUsername(username);
        signIn(UsernamePasswordAuthenticationToken.authenticated(fresh, null, fresh.getAuthorities()),
                request, response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    @ApiResponse(responseCode = "204", description = "Signed out; read /me again for the new token")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response,
                                       @Parameter(hidden = true) Authentication auth) {
        new SecurityContextLogoutHandler().logout(request, response, auth);
        return ResponseEntity.noContent().build();
    }

    private void signIn(Authentication auth, HttpServletRequest request, HttpServletResponse response) {
        if (auth.getPrincipal() instanceof StaffUser u) u.eraseCredentials();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
    }

    /** The half-done sign-in is gone or no longer holds: the password again. */
    private static ResponseEntity<ApiError> startAgain() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError(START_AGAIN));
    }

    private static ResponseEntity<ApiError> tooMany() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", Long.toString(LoginThrottle.WINDOW.toSeconds()))
                .body(new ApiError(LoginThrottle.TOO_MANY));
    }
}
