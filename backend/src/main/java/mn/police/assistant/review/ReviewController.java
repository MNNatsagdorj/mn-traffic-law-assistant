package mn.police.assistant.review;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Backs the review desk at /review.html (serve it from
 * src/main/resources/static/ once the backend is a Maven project).
 *
 * <p>The police official's time is the binding constraint on this product, so
 * the queue is ordered to spend it well: rows that already passed developer QA
 * first, then by how often the article is actually asked about. Reviewing 60
 * high-traffic provisions opens most of the product; reviewing all 2000 in
 * article order opens none of it for weeks.
 *
 * <p>Requires 003_review.sql. No authentication here: put it behind the
 * office network or a reverse-proxy login before anyone outside the team can
 * reach it — an unauthenticated "approve" endpoint is the gate with no lock.
 */
@RestController
@RequestMapping("/api/review")
public class ReviewController {

    private static final Set<String> KINDS = Set.of("penalty", "deadline");

    private final JdbcClient jdbc;

    public ReviewController(JdbcClient jdbc) { this.jdbc = jdbc; }

    @GetMapping("/queue")
    public List<Map<String, Object>> queue(
            @RequestParam(defaultValue = "legal") String stage,
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "60") int limit) {

        boolean legal = "legal".equals(stage);
        // qa_log.cited_ids hold chunk ids ('zorchil:14.7:p5'); the first two
        // segments are law:article, which is what the queue row carries.
        return jdbc.sql("""
                SELECT q.*,
                       COALESCE(f.asked, 0) AS asked_count
                FROM review_queue q
                LEFT JOIN (
                    SELECT split_part(cid, ':', 1) || ':' || split_part(cid, ':', 2) AS la,
                           count(*) AS asked
                    FROM (SELECT unnest(cited_ids) AS cid FROM qa_log) x
                    GROUP BY 1
                ) f ON f.la = q.law_id || ':' || q.article
                WHERE (:anyKind OR q.kind = :kind)
                  AND (NOT :legal OR q.qa_done)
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
                .query()
                .listOfRows();
    }

    @GetMapping("/progress")
    public List<Map<String, Object>> progress() {
        return jdbc.sql("SELECT * FROM review_progress").query().listOfRows();
    }

    @PostMapping("/decide")
    public Map<String, Object> decide(@RequestBody Decision d) {
        if (d.reviewer() == null || d.reviewer().isBlank()) {
            throw new IllegalArgumentException("reviewer name is required");
        }
        String table = table(d.kind());

        String sql = switch (d.action()) {
            // Developer QA. Records that the parser read the text correctly.
            // Deliberately does NOT open the gate.
            case "qa_pass" -> "UPDATE " + table
                    + " SET qa_by=:who, qa_at=now() WHERE id=:id";
            // Legal sign-off. This is the only action that makes a row servable.
            case "approve" -> "UPDATE " + table
                    + " SET verified_by=:who, verified_at=now() WHERE id=:id";
            case "reject" -> "UPDATE " + table
                    + " SET rejected_by=:who, rejected_at=now(),"
                    + " reject_reason=:reason WHERE id=:id";
            default -> throw new IllegalArgumentException("unknown action: " + d.action());
        };

        var stmt = jdbc.sql(sql).param("who", d.reviewer().trim()).param("id", d.rowId());
        if ("reject".equals(d.action())) {
            stmt = stmt.param("reason", d.reason() == null ? "" : d.reason());
        }
        int n = stmt.update();
        return Map.of("updated", n, "action", d.action());
    }

    /** Undo the last decision on a row, since a misclick should cost seconds. */
    @PostMapping("/undo")
    public Map<String, Object> undo(@RequestBody Decision d) {
        int n = jdbc.sql("UPDATE " + table(d.kind())
                + " SET verified_by=NULL, verified_at=NULL,"
                + " rejected_by=NULL, rejected_at=NULL, reject_reason=NULL,"
                + " qa_by=NULL, qa_at=NULL WHERE id=:id")
                .param("id", d.rowId()).update();
        return Map.of("updated", n);
    }

    /** The table name is interpolated into SQL, so it comes from a whitelist,
     *  never from the request. */
    private static String table(String kind) {
        if (kind == null || !KINDS.contains(kind)) {
            throw new IllegalArgumentException("unknown kind: " + kind);
        }
        return kind;
    }

    public record Decision(String kind, long rowId, String action,
                           String reviewer, String reason) {}
}
