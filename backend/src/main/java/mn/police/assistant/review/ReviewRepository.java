package mn.police.assistant.review;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Every statement the review desk runs: the queue, the decisions on penalty
 * and deadline rows, and the history those decisions leave (review_event).
 *
 * <p>{@link ReviewController} decides who may do what. The state a row must be
 * in for a decision to apply is here, in each UPDATE's WHERE: a decision that
 * no longer applies changes no row, and the method returns false.
 *
 * <p>Requires 003_review.sql, 005_reviewers.sql and 006_review_history.sql.
 */
@Repository
public class ReviewRepository {

    /**
     * The two reviewable tables. A table name is interpolated into SQL, which
     * is safe because it can only come from here: a request's kind reaches a
     * statement through {@link #of}, never as the string that was sent.
     */
    public enum Kind {
        PENALTY("penalty"), DEADLINE("deadline");

        private final String table;

        Kind(String table) { this.table = table; }

        /** The table's name, which is also the value of {@code kind} in review_queue and review_event. */
        public String table() { return table; }

        public static Optional<Kind> of(String kind) {
            for (Kind k : values()) {
                if (k.table.equals(kind)) return Optional.of(k);
            }
            return Optional.empty();
        }
    }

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

    /** What a row states, which is what its history is found by: a reload gives every row a new id. */
    public record Provision(String lawId, String article, String part) {}

    /** The account that QA'd a row; {@code by} is null while nobody has. */
    public record Qa(String by) {}

    /** Appended to every decision: neither signed off nor rejected yet. */
    private static final String OPEN = " AND verified_at IS NULL AND rejected_at IS NULL";
    /**
     * Every UPDATE names its reviewer for the history trigger
     * (006_review_history.sql), which records the event under this account
     * and clears the column; an UPDATE without it is recorded as source 'db'.
     */
    private static final String ACTOR = ", review_actor=:who";

    private final JdbcClient jdbc;

    public ReviewRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    // ------------------------------------------------------------------ queue

    /**
     * Rows at one stage, the most asked-about articles first.
     *
     * @param kind   null for both kinds
     * @param qaDone false: rows not yet QA'd (the QA stage); true: rows that
     *               passed QA (the legal stage)
     */
    public List<QueueRow> queue(Kind kind, boolean qaDone, int limit) {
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
                .param("legal", qaDone)
                .param("anyKind", kind == null)
                .param("kind", kind == null ? "" : kind.table())
                .param("lim", limit)
                .query(QueueRow.class)
                .list();
    }

    public List<Progress> progress() {
        return jdbc.sql("SELECT kind, signed_off, rejected, ready_for_official, needs_qa FROM review_progress")
                .query(Progress.class)
                .list();
    }

    // ---------------------------------------------------------------- history

    /**
     * One history entry, as both history queries return it (review_history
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

    /**
     * Review events, newest first.
     *
     * @param kind   null for both kinds
     * @param actor  only this account's events; null for everyone's
     * @param before only events with a smaller id, to page back; null from the newest
     */
    public List<HistoryEvent> history(Kind kind, String actor, Long before, int limit) {
        return jdbc.sql(HISTORY + """
                WHERE (:anyKind OR e.kind = :kind)
                  AND (NOT :mine OR e.actor = :who)
                  AND e.id < :before
                ORDER BY e.id DESC
                LIMIT :lim
                """)
                .param("anyKind", kind == null)
                .param("kind", kind == null ? "" : kind.table())
                .param("mine", actor != null)
                .param("who", actor == null ? "" : actor)
                .param("before", before == null ? Long.MAX_VALUE : before)
                .param("lim", limit)
                .query(HistoryEvent.class)
                .list();
    }

    /** What the row states; empty if there is no such row. */
    public Optional<Provision> provision(Kind kind, long rowId) {
        return jdbc.sql("SELECT law_id, article, part FROM " + kind.table() + " WHERE id = :id")
                .param("id", rowId)
                .query(Provision.class)
                .optional();
    }

    /** Every event on one provision — same kind, law, article and part — newest first, at most 200. */
    public List<HistoryEvent> provisionHistory(Kind kind, Provision provision) {
        return jdbc.sql(HISTORY + """
                WHERE e.kind = :kind
                  AND e.claim->>'law_id' = :law
                  AND e.claim->>'article' = :article
                  AND COALESCE(e.claim->>'part', '') = :part
                ORDER BY e.id DESC
                LIMIT 200
                """)
                .param("kind", kind.table())
                .param("law", provision.lawId())
                .param("article", provision.article())
                .param("part", provision.part() == null ? "" : provision.part())
                .query(HistoryEvent.class)
                .list();
    }

    // -------------------------------------------------------------- decisions
    // Each returns whether the row changed. It did not if the row is gone or
    // is no longer in the state the decision expects: a second click, a
    // second tab or a second reviewer.

    /** Developer QA: the parser read the text correctly. Does NOT open the gate. Only a row nobody has acted on. */
    public boolean qaPass(Kind kind, long rowId, String who) {
        return changed(jdbc.sql("UPDATE " + kind.table() + " SET qa_by=:who, qa_at=now()" + ACTOR
                + " WHERE id=:id AND qa_at IS NULL" + OPEN), rowId, who);
    }

    /**
     * Legal sign-off: the only action that makes a row servable. Only after
     * QA, and not by the account that QA'd it.
     */
    public boolean approve(Kind kind, long rowId, String who) {
        return changed(jdbc.sql("UPDATE " + kind.table() + " SET verified_by=:who, verified_at=now()" + ACTOR
                + " WHERE id=:id AND qa_at IS NOT NULL AND qa_by IS DISTINCT FROM :who" + OPEN), rowId, who);
    }

    /**
     * Each stage rejects only the rows in front of it.
     *
     * @param afterQa false: a row not yet QA'd (the QA stage); true: a row that passed QA (the legal stage)
     */
    public boolean reject(Kind kind, long rowId, String who, String reason, boolean afterQa) {
        return changed(jdbc.sql("UPDATE " + kind.table()
                        + " SET rejected_by=:who, rejected_at=now(), reject_reason=:reason" + ACTOR
                        + " WHERE id=:id AND qa_at IS " + (afterQa ? "NOT NULL" : "NULL") + OPEN)
                .param("reason", reason), rowId, who);
    }

    // Undo clears only the columns of one decision, and only if this account
    // made it; a QA pass only while the official has not acted on the row.

    public boolean undoQaPass(Kind kind, long rowId, String who) {
        return changed(jdbc.sql("UPDATE " + kind.table() + " SET qa_by=NULL, qa_at=NULL" + ACTOR
                + " WHERE id=:id AND qa_by=:who" + OPEN), rowId, who);
    }

    public boolean undoApprove(Kind kind, long rowId, String who) {
        return changed(jdbc.sql("UPDATE " + kind.table() + " SET verified_by=NULL, verified_at=NULL" + ACTOR
                + " WHERE id=:id AND verified_by=:who"), rowId, who);
    }

    public boolean undoReject(Kind kind, long rowId, String who) {
        return changed(jdbc.sql("UPDATE " + kind.table()
                + " SET rejected_by=NULL, rejected_at=NULL, reject_reason=NULL" + ACTOR
                + " WHERE id=:id AND rejected_by=:who"), rowId, who);
    }

    private static boolean changed(JdbcClient.StatementSpec update, long rowId, String who) {
        return update.param("who", who).param("id", rowId).update() > 0;
    }

    /** Who QA'd the row; empty if there is no such row. */
    public Optional<Qa> qa(Kind kind, long rowId) {
        return jdbc.sql("SELECT qa_by FROM " + kind.table() + " WHERE id = :id")
                .param("id", rowId)
                .query((rs, n) -> new Qa(rs.getString(1)))
                .optional();
    }

    public boolean exists(Kind kind, long rowId) {
        return jdbc.sql("SELECT count(*) FROM " + kind.table() + " WHERE id = :id")
                .param("id", rowId).query(Long.class).single() > 0;
    }
}
