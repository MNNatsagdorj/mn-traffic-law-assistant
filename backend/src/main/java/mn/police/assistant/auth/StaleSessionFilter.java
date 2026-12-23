package mn.police.assistant.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Objects;

/**
 * Ends a staff session when its account changed after sign-in: disabled, a
 * new role, a new password (set by the account on another device, or reset
 * by a super-admin), or its second factor reset or set up anew. Without this a
 * disabled account would keep its session, and its role, until the session
 * timed out. A session signed in without a second factor (made before 009)
 * ends too.
 *
 * <p>One primary-key lookup per signed-in request. Only the admin site signs
 * in, so the citizen chat never pays for it.
 */
final class StaleSessionFilter extends OncePerRequestFilter {

    private final UserDetailsService reviewers;

    StaleSessionFilter(UserDetailsService reviewers) {
        this.reviewers = reviewers;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof StaffUser signedIn && !current(signedIn)) {
            SecurityContextHolder.clearContext();
            HttpSession session = request.getSession(false);
            if (session != null) session.invalidate();
        }
        chain.doFilter(request, response);
    }

    private boolean current(StaffUser signedIn) {
        try {
            return reviewers.loadUserByUsername(signedIn.getUsername()) instanceof StaffUser now
                    && now.getRole().equals(signedIn.getRole())
                    && now.getPasswordStamp().equals(signedIn.getPasswordStamp())
                    && signedIn.getSecondFactorSince() != null
                    && Objects.equals(now.getSecondFactorSince(), signedIn.getSecondFactorSince());
        } catch (UsernameNotFoundException e) {
            return false;   // disabled
        }
    }
}
