package mn.police.assistant.review;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import mn.police.assistant.auth.SecurityConfig;
import mn.police.assistant.review.ReviewRepository.HistoryEvent;
import mn.police.assistant.review.ReviewRepository.Kind;
import mn.police.assistant.review.ReviewRepository.Progress;
import mn.police.assistant.review.ReviewRepository.Provision;
import mn.police.assistant.review.ReviewRepository.Qa;
import mn.police.assistant.review.ReviewRepository.QueueRow;
import mn.police.assistant.web.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Backs the review desk of the admin site (web-admin/).
 *
 * <p>The police official's time is the binding constraint on this product, so
 * the queue is ordered to spend it well: by how often the article is actually
 * asked about, then by article number. Reviewing 60 high-traffic provisions
 * opens most of the product; reviewing all 2000 in article order opens none
 * of it for weeks.
 *
 * <p>Who may do what follows from the signed-in account (SecurityConfig,
 * 005_reviewers.sql), never from the request body:
 * <ul>
 *   <li>{@code qa} works the QA stage: rows not yet QA'd; qa_pass or reject.</li>
 *   <li>{@code official} works the legal stage: QA'd rows; approve or reject.
 *       Not a row the same account QA'd.</li>
 * </ul>
 * Every decision applies only to a row still in the state that decision
 * expects, so a second click, a second tab or a second reviewer gets 409
 * instead of silently overwriting the first decision. Undo reverts one
 * decision — the columns of that action, made by the same account — and
 * never the stage before it. Undo does not erase anything from the record:
 * every decision and every undo is appended to review_event, which the desk
 * reads back through /history (recent events) and /history/provision (the
 * provision of the row on screen). Either role reads all of it.
 *
 * <p>Every statement is in {@link ReviewRepository}; this class holds the rules
 * about who may run which.
 */
@RestController
@RequestMapping("/api/review")
@ApiResponse(responseCode = "400", description = "Unknown kind or action",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
@ApiResponse(responseCode = "401", description = "Not signed in")
@ApiResponse(responseCode = "403", description = "The account's role may not do this, or no CSRF token",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
public class ReviewController {

    private static final Set<String> ACTIONS = Set.of("qa_pass", "approve", "reject");
    private static final int MAX_REASON_CHARS = 1000;

    enum Stage { QA, LEGAL }

    private final ReviewRepository reviews;

    public ReviewController(ReviewRepository reviews) { this.reviews = reviews; }

    /** {@code reviewer} is no longer read: the account decides who acted. */
    public record Decision(String kind, long rowId, String action, String reason) {}

    // ------------------------------------------------------------ endpoints

    @GetMapping("/queue")
    public List<QueueRow> queue(
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "60") int limit,
            Authentication auth) {

        boolean legal = stage(auth) == Stage.LEGAL;
        // The QA stage works rows not yet QA'd, the legal stage rows that passed QA.
        return reviews.queue(kindOrBoth(kind), legal, Math.max(1, Math.min(limit, 500)));
    }

    @GetMapping("/progress")
    public List<Progress> progress() {
        return reviews.progress();
    }

    /** Recent review events, newest first. {@code before} pages back by id. */
    @GetMapping("/history")
    public List<HistoryEvent> history(
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth) {
        return reviews.history(kindOrBoth(kind), mine ? auth.getName() : null, before,
                Math.max(1, Math.min(limit, 200)));
    }

    /**
     * The history of the provision a queue row states — same kind, law,
     * article and part — newest first. By provision rather than by row id:
     * a reload gives every row a new id, and what was decided on the row this
     * one replaced is exactly what the reviewer should see.
     */
    @GetMapping("/history/provision")
    public List<HistoryEvent> provisionHistory(@RequestParam String kind, @RequestParam long rowId) {
        Kind k = kind(kind);
        Provision provision = reviews.provision(k, rowId)
                .orElseThrow(() -> new ReviewException(HttpStatus.NOT_FOUND, NOT_FOUND));
        return reviews.provisionHistory(k, provision);
    }

    @PostMapping("/decide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @ApiResponse(responseCode = "404", description = "No such row",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Already decided, or not at this stage",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public void decide(@RequestBody Decision d, Authentication auth) {
        Kind kind = kind(d.kind());
        String action = action(d.action());
        Stage stage = stage(auth);
        String who = auth.getName();
        boolean changed = switch (action) {
            // Developer QA. Does NOT open the gate.
            case "qa_pass" -> {
                require(stage, Stage.QA);
                yield reviews.qaPass(kind, d.rowId(), who);
            }
            // Legal sign-off: the only action that makes a row servable.
            case "approve" -> {
                require(stage, Stage.LEGAL);
                yield reviews.approve(kind, d.rowId(), who);
            }
            // Each stage rejects only the rows in front of it.
            default -> reviews.reject(kind, d.rowId(), who, reason(d.reason()), stage == Stage.LEGAL);
        };
        if (!changed) throw whyNot(kind, d.rowId(), action, who);
    }

    /**
     * Undo one decision, since a misclick should cost seconds. Clears only the
     * columns of {@code action}, only if this account made that decision, and
     * a QA pass only while the official has not acted on the row. It used to
     * clear every column, so undoing an approval also threw away the QA.
     */
    @PostMapping("/undo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @ApiResponse(responseCode = "404", description = "No such row",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Not this account's decision, or the next stage acted",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public void undo(@RequestBody Decision d, Authentication auth) {
        Kind kind = kind(d.kind());
        String who = auth.getName();
        boolean changed = switch (action(d.action())) {
            case "qa_pass" -> reviews.undoQaPass(kind, d.rowId(), who);
            case "approve" -> reviews.undoApprove(kind, d.rowId(), who);
            default -> reviews.undoReject(kind, d.rowId(), who);
        };
        if (!changed) {
            if (!reviews.exists(kind, d.rowId())) throw new ReviewException(HttpStatus.NOT_FOUND, NOT_FOUND);
            throw new ReviewException(HttpStatus.CONFLICT, CANNOT_UNDO);
        }
    }

    // ---------------------------------------------------------------- helpers

    static Stage stage(Authentication auth) {
        Set<String> roles = auth == null ? Set.of() : auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        if (roles.contains("ROLE_" + SecurityConfig.ROLE_OFFICIAL)) return Stage.LEGAL;
        if (roles.contains("ROLE_" + SecurityConfig.ROLE_QA)) return Stage.QA;
        throw new AccessDeniedException("no review role");
    }

    private static void require(Stage actual, Stage needed) {
        if (actual != needed) throw new AccessDeniedException("wrong stage for this action");
    }

    /** A decision changed nothing: say why, in words the reviewer can act on. */
    private ReviewException whyNot(Kind kind, long id, String action, String who) {
        Optional<Qa> qa = reviews.qa(kind, id);
        if (qa.isEmpty()) return new ReviewException(HttpStatus.NOT_FOUND, NOT_FOUND);
        if ("approve".equals(action) && who.equals(qa.get().by())) {
            return new ReviewException(HttpStatus.CONFLICT, OWN_QA);
        }
        return new ReviewException(HttpStatus.CONFLICT, STALE);
    }

    private static String reason(String r) {
        if (r == null) return "";
        r = r.strip();
        return r.length() > MAX_REASON_CHARS ? r.substring(0, MAX_REASON_CHARS) : r;
    }

    private static String action(String a) {
        if (a == null || !ACTIONS.contains(a)) {
            throw new IllegalArgumentException("Тодорхойгүй үйлдэл: " + a);
        }
        return a;
    }

    /** A request's kind, as the only thing a statement accepts: one of the two tables. */
    private static Kind kind(String kind) {
        return Kind.of(kind).orElseThrow(() -> new IllegalArgumentException("Тодорхойгүй төрөл: " + kind));
    }

    /** The optional kind filter of a list: null when it is left out. */
    private static Kind kindOrBoth(String kind) {
        return kind == null || kind.isBlank() ? null : kind(kind);
    }

    // ------------------------------------------------------------ errors
    // The page shows "message" to the reviewer, so it is in Mongolian.

    static final String NOT_FOUND = "Мөр олдсонгүй.";
    static final String STALE = "Энэ мөр аль хэдийн шийдвэрлэгдсэн эсвэл энэ шатанд хамаарахгүй. "
            + "Жагсаалтыг дахин ачаална уу.";
    static final String OWN_QA = "Өөрийн шалгасан мөрийг өөрөө баталгаажуулж болохгүй.";
    static final String CANNOT_UNDO = "Зөвхөн өөрийн шийдвэрийг буцааж болно. "
            + "Дараагийн шат шийдвэр гаргасан бол буцаах боломжгүй.";
    public static final String FORBIDDEN = "Таны эрх энэ үйлдлийг хийхэд хүрэлцэхгүй.";

    static class ReviewException extends RuntimeException {
        final HttpStatus status;
        ReviewException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }
    }

    @ExceptionHandler(ReviewException.class)
    ResponseEntity<ApiError> onReview(ReviewException e) {
        return ResponseEntity.status(e.status).body(new ApiError(e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> onBadRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(new ApiError(e.getMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> onForbidden() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ApiError(FORBIDDEN));
    }
}
