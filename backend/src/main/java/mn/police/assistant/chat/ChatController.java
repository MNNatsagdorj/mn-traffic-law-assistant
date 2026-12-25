package mn.police.assistant.chat;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

import java.util.Map;

/**
 * POST /api/chat returns one validated {@link AnswerContract}.
 * POST /api/chat/stream returns server-sent events: "progress" while tools
 * run, "found" with what the search with the question found, "draft" with
 * what the model has written so far (no figure no tool returned:
 * AnswerDraft), then "answer" with the same validated contract.
 *
 * <p>Both are POST so the question never lands in a URL, an access log or a
 * proxy cache: people describe accidents with plate and register numbers.
 * The question and the answer are stored only encrypted, in qa_log
 * (QaLogWriter, 008_admin.sql), and the client address only as a keyed hash;
 * nothing here writes the question to the application log.
 *
 * <p>Questions per client address are limited (RateLimitFilter, 429).
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    static final int MAX_QUESTION_CHARS = 2000;

    private final ChatService chat;

    public ChatController(ChatService chat) { this.chat = chat; }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public AnswerContract ask(@RequestBody Question q, HttpServletRequest request) {
        return chat.answer(text(q), request.getRemoteAddr(), null);
    }

    @PostMapping(path = "/stream", consumes = MediaType.APPLICATION_JSON_VALUE,
                 produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Object>> stream(@RequestBody Question q, HttpServletRequest request) {
        return chat.events(text(q), request.getRemoteAddr())
                .map(e -> ServerSentEvent.<Object>builder(switch (e.type()) {
                            case "answer" -> e.answer();
                            case "found" -> Map.of("hits", e.hits());
                            case "draft" -> e.draft();
                            default -> Map.of("step", e.step());
                        })
                        .event(e.type())
                        .build())
                .onErrorResume(ChatService.ModelUnavailableException.class,
                        e -> Flux.just(ServerSentEvent.<Object>builder(Map.of("message", UNAVAILABLE))
                                .event("error").build()));
    }

    @ExceptionHandler(ChatService.ModelUnavailableException.class)
    ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("message", UNAVAILABLE));
    }

    private static final String UNAVAILABLE =
            "Үйлчилгээ түр ажиллахгүй байна. Дараа дахин оролдоно уу.";

    private static String text(Question q) {
        String t = q == null || q.text() == null ? "" : q.text().strip();
        if (t.isEmpty() || t.length() > MAX_QUESTION_CHARS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "text must be 1–" + MAX_QUESTION_CHARS + " characters");
        }
        return t;
    }

    public record Question(String text) {}
}
