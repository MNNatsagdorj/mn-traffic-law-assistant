package mn.police.assistant.auth;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import mn.police.assistant.admin.AccountRepository;
import mn.police.assistant.web.ApiError;
import mn.police.assistant.web.ApiException;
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
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff sign-in for the admin site.
 *
 * <p>The site first reads /me: signed in or not, it gets the CSRF token every
 * POST must carry, sign-in included. After sign-in or sign-out it reads /me
 * again, because both change the session and its token.
 *
 * <p>Sign-in failures are counted per name and address ({@link LoginThrottle});
 * past the limit the answer is 429 and the password is not checked.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    static final String BAD_CREDENTIALS = "Нэвтрэх нэр эсвэл нууц үг буруу байна.";
    static final String WRONG_CURRENT = "Одоогийн нууц үг буруу байна.";
    static final String SAME_PASSWORD = "Шинэ нууц үг одоогийнхоос өөр байх ёстой.";

    private final AuthenticationManager authentication;
    private final SecurityContextRepository contexts;
    private final CsrfTokenRepository csrfTokens;
    private final LoginThrottle throttle;
    private final UserDetailsService reviewers;
    private final Passwords passwords;
    private final AccountRepository accounts;

    public AuthController(AuthenticationManager authentication, SecurityContextRepository contexts,
                          CsrfTokenRepository csrfTokens, LoginThrottle throttle, UserDetailsService reviewers,
                          Passwords passwords, AccountRepository accounts) {
        this.authentication = authentication;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
        this.throttle = throttle;
        this.reviewers = reviewers;
        this.passwords = passwords;
        this.accounts = accounts;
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

    /** 204, or 401 with the same message for a wrong name and a wrong password. */
    @PostMapping("/login")
    @ApiResponse(responseCode = "204", description = "Signed in; read /me again for the new token")
    @ApiResponse(responseCode = "401", description = "Wrong name or password",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "Missing or stale CSRF token")
    @ApiResponse(responseCode = "429", description = "Too many failures from this address; Retry-After says when to retry",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public ResponseEntity<ApiError> login(@RequestBody Login body, HttpServletRequest request,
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
        throttle.succeeded(username, address);
        // A new session id (no fixation) and a new CSRF token for the signed-in session.
        request.getSession(true);
        request.changeSessionId();
        csrfTokens.saveToken(null, request, response);
        signIn(auth, request, response);
        return ResponseEntity.noContent().build();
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

    private static ResponseEntity<ApiError> tooMany() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", Long.toString(LoginThrottle.WINDOW.toSeconds()))
                .body(new ApiError(LoginThrottle.TOO_MANY));
    }
}
