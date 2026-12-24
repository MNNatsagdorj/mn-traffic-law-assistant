package mn.police.assistant.faq;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Every statement on {@code faq} and {@code faq_event} (011_faq.sql). Who
 * wrote, approved and retired an answer, and when, is set by the table's
 * trigger from {@code changed_by}; the statements here only name the account.
 *
 * <p>A decision applies only to an answer still in the state it expects, and
 * an approval or an edit only to the text the account was shown
 * ({@code writtenAt}, which changes with every edit): a second click, or a
 * change by someone else in between, changes nothing, and the caller says so.
 */
@Repository
public class FaqRepository {

    /**
     * One answer as the desk lists it.
     *
     * @param wordings other ways the question is asked: matched, not shown
     * @param inForce  every provision it cites is in force
     * @param served   approved, and the cited provisions' text is as it was
     *                 when approved: what the chat would serve. Approved but
     *                 not served means the law changed since.
     */
    public record Faq(long id, String question, List<String> wordings, String answer, List<String> chunkIds,
                      String status,
                      String writtenBy, String writtenByName, OffsetDateTime writtenAt,
                      String approvedBy, String approvedByName, OffsetDateTime approvedAt,
                      String retiredBy, String retiredByName, OffsetDateTime retiredAt,
                      boolean inForce, boolean served) {

        /** The question, then the other wordings: in the order of the embeddings. */
        public List<String> allWordings() {
            return java.util.stream.Stream.concat(java.util.stream.Stream.of(question), wordings.stream()).toList();
        }
    }

    /** The answer as it stood after the event; before it, for 'deleted'. */
    public record FaqEvent(long id, OffsetDateTime at, long faqId, String event, String source,
                           String actor, String actorName, String question, List<String> wordings,
                           String answer, List<String> chunkIds, String status) {}

    /**
     * An answer and how close its nearest wording is to the question asked
     * (cosine similarity), and which wording that is.
     */
    public record Match(Faq faq, double similarity, String wording) {}

    private static final String COLUMNS = """
            f.id, f.question, f.wordings, f.answer, f.chunk_ids, f.status,
            f.written_by, w.display_name AS written_by_name, f.written_at,
            f.approved_by, a.display_name AS approved_by_name, f.approved_at,
            f.retired_by, r.display_name AS retired_by_name, f.retired_at,
            faq_basis(f.chunk_ids) IS NOT NULL AS in_force,
            COALESCE(f.status = 'approved' AND f.basis = faq_basis(f.chunk_ids), false) AS served
            """;

    private static final String JOINS = """
            LEFT JOIN reviewer w ON w.username = f.written_by
            LEFT JOIN reviewer a ON a.username = f.approved_by
            LEFT JOIN reviewer r ON r.username = f.retired_by
            """;

    private static final String SERVED = "f.status = 'approved' AND f.basis = faq_basis(f.chunk_ids)";

    private final JdbcClient jdbc;

    public FaqRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** Drafts first, as they wait for someone; then approved, then retired; newest first in each. */
    public List<Faq> list() {
        return jdbc.sql("SELECT " + COLUMNS + "FROM faq f\n" + JOINS + """
                ORDER BY CASE f.status WHEN 'draft' THEN 0 WHEN 'approved' THEN 1 ELSE 2 END,
                         GREATEST(f.written_at, f.approved_at, f.retired_at) DESC, f.id DESC
                """)
                .query(FAQ)
                .list();
    }

    public Optional<Faq> find(long id) {
        return jdbc.sql("SELECT " + COLUMNS + "FROM faq f\n" + JOINS + "WHERE f.id = :id")
                .param("id", id)
                .query(FAQ)
                .optional();
    }

    /**
     * The answers nearest to {@code vector} by their nearest wording, nearest
     * first. Read whole: they are tens, not thousands.
     *
     * @param servedOnly only what the chat would serve ({@link Faq#served});
     *                   otherwise every answer not retired
     */
    public List<Match> nearest(String vector, boolean servedOnly, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + ", m.similarity, m.ord\n"
                        + "FROM faq f\n"
                        + """
                          CROSS JOIN LATERAL (
                              SELECT 1 - (e.v <=> CAST(:vec AS vector)) AS similarity, e.ord
                              FROM unnest(f.embeddings) WITH ORDINALITY AS e(v, ord)
                              ORDER BY e.v <=> CAST(:vec AS vector), e.ord
                              LIMIT 1) m
                          """
                        + JOINS
                        + "WHERE " + (servedOnly ? SERVED : "f.status <> 'retired'") + "\n"
                        + "ORDER BY m.similarity DESC, f.id\n"
                        + "LIMIT :lim")
                .param("vec", vector)
                .param("lim", limit)
                .query((rs, n) -> {
                    Faq f = FAQ.mapRow(rs, n);
                    return new Match(f, rs.getDouble("similarity"), f.allWordings().get(rs.getInt("ord") - 1));
                })
                .list();
    }

    /** A new draft, written by {@code who}; its id. {@code vectors}: one per wording, the question's first. */
    public long insert(String question, List<String> wordings, String answer, List<String> chunkIds,
                       List<String> vectors, String who) {
        return jdbc.sql("""
                INSERT INTO faq (question, wordings, answer, chunk_ids, embeddings, changed_by)
                VALUES (:q, CAST(:w AS text[]), :a, CAST(:ids AS text[]), CAST(:vecs AS vector[]), :who)
                RETURNING id
                """)
                .param("q", question)
                .param("w", wordings.toArray(new String[0]))
                .param("a", answer)
                .param("ids", chunkIds.toArray(new String[0]))
                .param("vecs", vectorArray(vectors))
                .param("who", who)
                .query(Long.class)
                .single();
    }

    /**
     * The answer rewritten by {@code who}, if its text is still what they were
     * shown: a draft again, whatever it was (the trigger).
     */
    public boolean edit(long id, OffsetDateTime seen, String question, List<String> wordings, String answer,
                        List<String> chunkIds, List<String> vectors, String who) {
        return jdbc.sql("""
                UPDATE faq SET question = :q, wordings = CAST(:w AS text[]), answer = :a,
                               chunk_ids = CAST(:ids AS text[]), embeddings = CAST(:vecs AS vector[]),
                               changed_by = :who
                WHERE id = :id AND written_at = :seen
                """)
                .param("id", id)
                .param("seen", seen)
                .param("q", question)
                .param("w", wordings.toArray(new String[0]))
                .param("a", answer)
                .param("ids", chunkIds.toArray(new String[0]))
                .param("vecs", vectorArray(vectors))
                .param("who", who)
                .update() == 1;
    }

    /** Approved by {@code who}, if still a draft with the text they were shown. */
    public boolean approve(long id, OffsetDateTime seen, String who) {
        return jdbc.sql("""
                UPDATE faq SET status = 'approved', changed_by = :who
                WHERE id = :id AND status = 'draft' AND written_at = :seen
                """)
                .param("id", id)
                .param("seen", seen)
                .param("who", who)
                .update() == 1;
    }

    /** An approved answer back to draft, unedited, to be approved again. */
    public boolean reopen(long id, String who) {
        return jdbc.sql("UPDATE faq SET status = 'draft', changed_by = :who WHERE id = :id AND status = 'approved'")
                .param("id", id)
                .param("who", who)
                .update() == 1;
    }

    public boolean retire(long id, String who) {
        return jdbc.sql("""
                UPDATE faq SET status = 'retired', changed_by = :who
                WHERE id = :id AND status IN ('draft', 'approved')
                """)
                .param("id", id)
                .param("who", who)
                .update() == 1;
    }

    /** Everything that happened to one answer, newest first. */
    public List<FaqEvent> events(long faqId) {
        return jdbc.sql("""
                SELECT e.id, e.at, e.faq_id, e.event, e.source, e.actor, r.display_name AS actor_name,
                       e.question, e.wordings, e.answer, e.chunk_ids, e.status
                FROM faq_event e
                LEFT JOIN reviewer r ON r.username = e.actor
                WHERE e.faq_id = :id
                ORDER BY e.at DESC, e.id DESC
                """)
                .param("id", faqId)
                .query((rs, n) -> new FaqEvent(rs.getLong("id"), rs.getObject("at", OffsetDateTime.class),
                        rs.getLong("faq_id"), rs.getString("event"), rs.getString("source"),
                        rs.getString("actor"), rs.getString("actor_name"), rs.getString("question"),
                        texts(rs, "wordings"), rs.getString("answer"), texts(rs, "chunk_ids"),
                        rs.getString("status")))
                .list();
    }

    private static final RowMapper<Faq> FAQ = (rs, n) -> new Faq(
            rs.getLong("id"), rs.getString("question"), texts(rs, "wordings"), rs.getString("answer"),
            texts(rs, "chunk_ids"), rs.getString("status"),
            rs.getString("written_by"), rs.getString("written_by_name"),
            rs.getObject("written_at", OffsetDateTime.class),
            rs.getString("approved_by"), rs.getString("approved_by_name"),
            rs.getObject("approved_at", OffsetDateTime.class),
            rs.getString("retired_by"), rs.getString("retired_by_name"),
            rs.getObject("retired_at", OffsetDateTime.class),
            rs.getBoolean("in_force"), rs.getBoolean("served"));

    private static List<String> texts(ResultSet rs, String column) throws SQLException {
        Array a = rs.getArray(column);
        return a == null ? List.of() : List.copyOf(Arrays.asList((String[]) a.getArray()));
    }

    /** Vectors in pgvector's text form ('[x,y]') as one array literal: {"[x,y]","[z,w]"}. */
    static String vectorArray(List<String> vectors) {
        return vectors.stream().map(v -> "\"" + v + "\"").collect(Collectors.joining(",", "{", "}"));
    }
}
