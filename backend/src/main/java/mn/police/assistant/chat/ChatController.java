package mn.police.assistant.chat;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import mn.police.assistant.web.ApiError;
import mn.police.assistant.web.ApiException;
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
 * POST /api/chat/stream returns server-sent events: "offer" with the
 * question of a reviewed answer near the one asked, when there is one,
 * "progress" while tools
 * run, "found" with what the search with the question found, "draft" with
 * what the model has written so far (no figure no tool returned:
 * AnswerDraft), then "answer" with the same validated contract.
 * POST /api/chat/reviewed returns the reviewed answer offered, which the
 * reader took in place of the model's.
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
                            // Not how near: the page offers the question, the reader judges.
                            case "offer" -> new Offer(e.offer().faqId(), e.offer().question());
                            default -> Map.of("step", e.step());
                        })
                        .event(e.type())
                        .build())
                .onErrorResume(ChatService.ModelUnavailableException.class,
                        e -> Flux.just(ServerSentEvent.<Object>builder(Map.of("message", UNAVAILABLE))
                                .event("error").build()));
    }

    /**
     * The reviewed answer {@code faqId}, offered with the answer to {@code text}
     * and taken in its place; 404 when it is not offered for that question
     * now (retired since, its law changed). Logged as taken (ChatService.taken).
     */
    @Operation(operationId = "chatReviewed")
    @PostMapping(path = "/reviewed", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ApiResponse(responseCode = "200", description = "The reviewed answer",
            content = @Content(schema = @Schema(implementation = AnswerContract.class)))
    @ApiResponse(responseCode = "404", description = "Not offered for this question now",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "503", description = "The embedding server or the database does not answer",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public AnswerContract taken(@RequestBody Taken t, HttpServletRequest request) {
        String question = text(new Question(t == null ? null : t.text()));
        if (t.faqId() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "faqId is required");
        return chat.taken(question, t.faqId(), request.getRemoteAddr())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, GONE));
    }

    @ExceptionHandler(ChatService.ModelUnavailableException.class)
    ResponseEntity<Map<String, String>> unavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("message", UNAVAILABLE));
    }

    private static final String UNAVAILABLE =
            "Үйлчилгээ түр ажиллахгүй байна. Дараа дахин оролдоно уу.";

    static final String GONE =
            "Энэ хянагдсан хариулт одоогоор өгөгдөхгүй байна. Асуултаа дахин асууна уу.";

    private static String text(Question q) {
        String t = q == null || q.text() == null ? "" : q.text().strip();
        if (t.isEmpty() || t.length() > MAX_QUESTION_CHARS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "text must be 1–" + MAX_QUESTION_CHARS + " characters");
        }
        return t;
    }

    public record Question(String text) {}

    /** An "offer" event's data: the reviewed answer's id and its question. */
    record Offer(long faqId, String question) {}

    /** The question asked, and the reviewed answer offered with its answer that the reader took. */
    public record Taken(String text, Long faqId) {}
}
