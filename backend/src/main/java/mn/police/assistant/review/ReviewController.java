package mn.police.assistant.review;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import mn.police.assistant.auth.SecurityConfig;
import mn.police.assistant.web.ApiError;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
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
 * <p>Requires 003_review.sql, 005_reviewers.sql and 006_review_history.sql.
 */
@RestController
@RequestMapping("/api/review")
@ApiResponse(responseCode = "400", description = "Unknown kind or action",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
@ApiResponse(responseCode = "401", description = "Not signed in")
@ApiResponse(responseCode = "403", description = "The account's role may not do this, or no CSRF token",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
public class ReviewController {

    private static final Set<String> KINDS = Set.of("penalty", "deadline");
    private static final Set<String> ACTIONS = Set.of("qa_pass", "approve", "reject");
    private static final int MAX_REASON_CHARS = 1000;

    /** Appended to every decision: neither signed off nor rejected yet. */
    private static final String OPEN = " AND verified_at IS NULL AND rejected_at IS NULL";
    /**
     * Every UPDATE names its reviewer for the history trigger
     * (006_review_history.sql), which records the event under this account
     * and clears the column; an UPDATE without it is recorded as source 'db'.
     */
    private static final String ACTOR = ", review_actor=:who";

    enum Stage { QA, LEGAL }

    private final JdbcClient jdbc;

    public ReviewController(JdbcClient jdbc) { this.jdbc = jdbc; }

    // ------------------------------------------------------------ API types

    /**
     * One row awaiting review: the machine's claim ({@code value},
     * {@code valueUnit}, {@code detail}) next to the article text it was
     * parsed from. {@code askedCount}: how often citizens' answers cited the
     * article (qa_log), which orders the queue.
     */
    public record QueueRow(String kind, long rowId, String lawId, String lawName, String article, String part,
                           String value, String valueUnit, String detail, String rawExcerpt,
                           String articleText, String headingPath, String sourceUrl,
                           boolean qaDone, long askedCount) {}

    public record Progress(String kind, long signedOff, long rejected, long readyForOfficial, long needsQa) {}

    /**
     * One review_event, as the desk shows it.
     *
     * @param event       qa_pass, approve, reject, undo_qa_pass, undo_approve,
     *                    undo_reject, edit, claim_edited, removed, carried_over
     * @param source      desk, load or db
     * @param lost        the loader removed the row and did not carry its
     *                    decision over in the same load
     * @param textChanged the article text the event saw is not the text served now
     */
    public record HistoryEvent(long id, OffsetDateTime at, String kind, long rowId, String event, String source,
                               String actor, String actorName, String lawId, String lawName, String article,
                               String part, String value, String reason, String headingPath,
                               boolean textChanged, boolean lost) {}

    /** {@code reviewer} is no longer read: the account decides who acted. */
    public record Decision(String kind, long rowId, String action, String reason) {}

    // ------------------------------------------------------------ endpoints

    @GetMapping("/queue")
    public List<QueueRow> queue(
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "60") int limit,
            Authentication auth) {

        boolean legal = stage(auth) == Stage.LEGAL;
        if (kind != null && !kind.isBlank()) table(kind);
        // qa_log.cited_ids hold chunk ids ('zorchil:14.7:p5'); the first two
        // segments are law:article, which is what the queue row carries.
        // The QA stage shows rows not yet QA'd and the legal stage only rows
        // that passed QA; before this, the QA queue also listed rows already
        // QA'd, so a developer kept re-reading work that was done.
        return jdbc.sql("""
                SELECT q.kind, q.row_id, q.law_id, l.name_mn AS law_name, q.article, q.part,
                       q.value, q.value_unit, q.detail, q.raw_excerpt, q.article_text,
                       q.heading_path, q.source_url, q.qa_done,
                       COALESCE(f.asked, 0) AS asked_count
                FROM review_queue q
                LEFT JOIN law l ON l.id = q.law_id
                LEFT JOIN (
                    SELECT split_part(cid, ':', 1) || ':' || split_part(cid, ':', 2) AS la,
                           count(*) AS asked
                    FROM (SELECT unnest(cited_ids) AS cid FROM qa_log) x
                    GROUP BY 1
                ) f ON f.la = q.law_id || ':' || q.article
                WHERE (:anyKind OR q.kind = :kind)
                  AND q.qa_done = :legal
                ORDER BY f.asked DESC NULLS LAST,
                         q.kind,
                         -- numeric article order while qa_log is empty:
                         -- 1.12 before 2.2, not '1.12' < '10.1' < '2.2'
                         string_to_array(regexp_replace(q.article, '[^0-9.]', '', 'g'), '.')::int[],
                         q.row_id
                LIMIT :lim
                """)
                .param("legal", legal)
                .param("anyKind", kind == null || kind.isBlank())
                .param("kind", kind == null ? "" : kind)
                .param("lim", Math.max(1, Math.min(limit, 500)))
                .query(QueueRow.class)
                .list();
    }

    @GetMapping("/progress")
    public List<Progress> progress() {
        return jdbc.sql("SELECT kind, signed_off, rejected, ready_for_official, needs_qa FROM review_progress")
                .query(Progress.class)
                .list();
    }

    /**
     * One history entry, as both history endpoints return it (review_history
     * of 006 plus what the desk needs to read it):
     * <ul>
     *   <li>{@code lost}: the loader removed a row with a decision and did not
     *       carry that decision over in the same load — the re-parse changed
     *       the claim, or the provision is gone, so the decision no longer
     *       applies. A carried-over removal is the routine half of a reload.</li>
     *   <li>{@code text_changed}: the article text the event saw is not the
     *       text served now.</li>
     * </ul>
     */
    private static final String HISTORY = """
            SELECT e.id, e.at, e.kind, e.row_id, e.event, e.source, e.actor, h.actor_name,
                   h.law_id, l.name_mn AS law_name, h.article, h.part, h.value, e.reason,
                   c.heading_path,
                   (e.source_text IS NOT NULL AND c.text IS NOT NULL
                       AND e.source_text <> c.text) AS text_changed,
                   (e.event = 'removed' AND e.source = 'load' AND NOT EXISTS (
                       SELECT 1 FROM review_event k
                       WHERE k.event = 'carried_over' AND k.kind = e.kind AND k.at = e.at
                         AND k.claim->>'chunk_id' = e.claim->>'chunk_id'
                         AND k.decision = e.decision)) AS lost
            FROM review_event e
            JOIN review_history h ON h.id = e.id
            LEFT JOIN law l ON l.id = h.law_id
            LEFT JOIN chunk c ON c.chunk_id = e.claim->>'chunk_id'
            """;

    /** Recent review events, newest first. {@code before} pages back by id. */
    @GetMapping("/history")
    public List<HistoryEvent> history(
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit,
            Authentication auth) {
        if (kind != null && !kind.isBlank()) table(kind);
        return jdbc.sql(HISTORY + """
                WHERE (:anyKind OR e.kind = :kind)
                  AND (NOT :mine OR e.actor = :who)
                  AND e.id < :before
                ORDER BY e.id DESC
                LIMIT :lim
                """)
                .param("anyKind", kind == null || kind.isBlank())
                .param("kind", kind == null ? "" : kind)
                .param("mine", mine)
                .param("who", auth.getName())
                .param("before", before == null ? Long.MAX_VALUE : before)
                .param("lim", Math.max(1, Math.min(limit, 200)))
                .query(HistoryEvent.class)
                .list();
    }

    /**
     * The history of the provision a queue row states — same kind, law,
     * article and part — newest first. By provision rather than by row id:
     * a reload gives every row a new id, and what was decided on the row this
     * one replaced is exactly what the reviewer should see.
     */
    @GetMapping("/history/provision")
    public List<HistoryEvent> provisionHistory(@RequestParam String kind, @RequestParam long rowId) {
        String table = table(kind);
        Map<String, Object> row = jdbc.sql("SELECT law_id, article, part FROM " + table + " WHERE id = :id")
                .param("id", rowId)
                .query()
                .listOfRows()
                .stream()
                .findFirst()
                .orElseThrow(() -> new ReviewException(HttpStatus.NOT_FOUND, NOT_FOUND));
        return jdbc.sql(HISTORY + """
                WHERE e.kind = :kind
                  AND e.claim->>'law_id' = :law
                  AND e.claim->>'article' = :article
                  AND COALESCE(e.claim->>'part', '') = :part
                ORDER BY e.id DESC
                LIMIT 200
                """)
                .param("kind", table)
                .param("law", row.get("law_id"))
                .param("article", row.get("article"))
                .param("part", row.get("part") == null ? "" : row.get("part"))
                .query(HistoryEvent.class)
                .list();
    }

    @PostMapping("/decide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @ApiResponse(responseCode = "404", description = "No such row",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "Already decided, or not at this stage",
            content = @Content(schema = @Schema(implementation = ApiError.class)))
    public void decide(@RequestBody Decision d, Authentication auth) {
        String table = table(d.kind());
        String action = action(d.action());
        Stage stage = stage(auth);
        String sql = switch (action) {
            // Developer QA: the parser read the text correctly. Does NOT open the gate.
            case "qa_pass" -> {
                require(stage, Stage.QA);
                yield "UPDATE " + table + " SET qa_by=:who, qa_at=now()" + ACTOR
                        + " WHERE id=:id AND qa_at IS NULL" + OPEN;
            }
            // Legal sign-off: the only action that makes a row servable. Only
            // after QA, and not by the account that QA'd it.
            case "approve" -> {
                require(stage, Stage.LEGAL);
                yield "UPDATE " + table + " SET verified_by=:who, verified_at=now()" + ACTOR
                        + " WHERE id=:id AND qa_at IS NOT NULL AND qa_by IS DISTINCT FROM :who" + OPEN;
            }
            // Each stage rejects only the rows in front of it.
            default -> "UPDATE " + table
                    + " SET rejected_by=:who, rejected_at=now(), reject_reason=:reason" + ACTOR
                    + " WHERE id=:id AND qa_at IS " + (stage == Stage.QA ? "NULL" : "NOT NULL") + OPEN;
        };
        int n = jdbc.sql(sql)
                .param("who", auth.getName())
                .param("id", d.rowId())
                .param("reason", reason(d.reason()))
                .update();
        if (n == 0) throw whyNot(table, d.rowId(), action, auth.getName());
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
        String table = table(d.kind());
        String sql = switch (action(d.action())) {
            case "qa_pass" -> "UPDATE " + table + " SET qa_by=NULL, qa_at=NULL" + ACTOR
                    + " WHERE id=:id AND qa_by=:who" + OPEN;
            case "approve" -> "UPDATE " + table + " SET verified_by=NULL, verified_at=NULL" + ACTOR
                    + " WHERE id=:id AND verified_by=:who";
            default -> "UPDATE " + table
                    + " SET rejected_by=NULL, rejected_at=NULL, reject_reason=NULL" + ACTOR
                    + " WHERE id=:id AND rejected_by=:who";
        };
        int n = jdbc.sql(sql).param("who", auth.getName()).param("id", d.rowId()).update();
        if (n == 0) {
            if (!exists(table, d.rowId())) throw new ReviewException(HttpStatus.NOT_FOUND, NOT_FOUND);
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
    private ReviewException whyNot(String table, long id, String action, String who) {
        List<Map<String, Object>> row = jdbc.sql("SELECT qa_by FROM " + table + " WHERE id = :id")
                .param("id", id).query().listOfRows();
        if (row.isEmpty()) return new ReviewException(HttpStatus.NOT_FOUND, NOT_FOUND);
        if ("approve".equals(action) && who.equals(row.get(0).get("qa_by"))) {
            return new ReviewException(HttpStatus.CONFLICT, OWN_QA);
        }
        return new ReviewException(HttpStatus.CONFLICT, STALE);
    }

    private boolean exists(String table, long id) {
        return jdbc.sql("SELECT count(*) FROM " + table + " WHERE id = :id")
                .param("id", id).query(Long.class).single() > 0;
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

    /** The table name is interpolated into SQL, so it comes from a whitelist,
     *  never from the request. */
    private static String table(String kind) {
        if (kind == null || !KINDS.contains(kind)) {
            throw new IllegalArgumentException("Тодорхойгүй төрөл: " + kind);
        }
        return kind;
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
