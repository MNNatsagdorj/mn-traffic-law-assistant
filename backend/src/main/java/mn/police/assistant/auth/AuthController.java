package mn.police.assistant.auth;

import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import mn.police.assistant.web.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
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
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    static final String BAD_CREDENTIALS = "Нэвтрэх нэр эсвэл нууц үг буруу байна.";

    private final AuthenticationManager authentication;
    private final SecurityContextRepository contexts;
    private final CsrfTokenRepository csrfTokens;

    public AuthController(AuthenticationManager authentication, SecurityContextRepository contexts,
                          CsrfTokenRepository csrfTokens) {
        this.authentication = authentication;
        this.contexts = contexts;
        this.csrfTokens = csrfTokens;
    }

    /**
     * @param stage {@code qa} (developer QA) or {@code legal} (official's
     *              sign-off); null when not signed in
     */
    public record Me(boolean authenticated, String username, String displayName, String role, String stage,
                     String csrfHeader, String csrfToken) {}

    public record Login(String username, String password) {}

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
        String stage = auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_" + SecurityConfig.ROLE_OFFICIAL)) ? "legal" : "qa";
        return new Me(true, auth.getName(), displayName, role, stage, csrf.getHeaderName(), csrf.getToken());
    }

    /** 204, or 401 with the same message for a wrong name and a wrong password. */
    @PostMapping("/login")
    @ApiResponse(responseCode = "204", description = "Signed in; read /me again for the new token")
    @ApiResponse(responseCode = "401", description = "Wrong name or password",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "403", description = "Missing or stale CSRF token")
    public ResponseEntity<ApiError> login(@RequestBody Login body, HttpServletRequest request,
                                          HttpServletResponse response) {
        Authentication auth;
        try {
            auth = authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(
                    SecurityConfig.normalize(body.username()), body.password() == null ? "" : body.password()));
        } catch (AuthenticationException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(new ApiError(BAD_CREDENTIALS));
        }
        // A new session id (no fixation) and a new CSRF token for the signed-in session.
        request.getSession(true);
        request.changeSessionId();
        csrfTokens.saveToken(null, request, response);

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    @ApiResponse(responseCode = "204", description = "Signed out; read /me again for the new token")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response,
                                       @Parameter(hidden = true) Authentication auth) {
        new SecurityContextLogoutHandler().logout(request, response, auth);
        return ResponseEntity.noContent().build();
    }
}
