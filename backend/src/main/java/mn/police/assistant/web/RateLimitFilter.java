package mn.police.assistant.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Questions per client address and minute. Every question costs a model
 * call, and on one PC a handful of them at once is the whole capacity, so a
 * single client must not be able to take it.
 *
 * <p>The address is the one the reverse proxy reports
 * (server.forward-headers-strategy=native trusts private-range proxies only).
 * Mobile networks put many people behind one address, so the limit is set for
 * a shared address, not for one person: app.rate-limit.chat-per-minute.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    public static final String TOO_MANY_QUESTIONS =
            "Хэт олон асуулт ирлээ. Нэг минутын дараа дахин оролдоно уу.";
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final RateCounter counter;
    private final int perMinute;
    private final ObjectMapper json = new ObjectMapper();

    public RateLimitFilter(RateCounter counter, int perMinute) {
        this.counter = counter;
        this.perMinute = perMinute;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !"POST".equals(request.getMethod())
                || !(path.equals("/api/chat") || path.startsWith("/api/chat/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (counter.hit("chat:" + request.getRemoteAddr(), WINDOW) > perMinute) {
            tooMany(response, WINDOW, TOO_MANY_QUESTIONS, json);
            return;
        }
        chain.doFilter(request, response);
    }

    /** 429 with Retry-After and the site's error shape. */
    public static void tooMany(HttpServletResponse response, Duration retryAfter, String message, ObjectMapper json)
            throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", Long.toString(retryAfter.toSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getWriter(), new ApiError(message));
    }
}
