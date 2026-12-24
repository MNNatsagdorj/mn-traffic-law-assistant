package mn.police.assistant.qalog;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Every statement on the question log (008_admin.sql): qa_log, pii_access,
 * reveal_question() and purge_qa_log(). The backend's role can write every
 * qa_log column but read only the clear ones; the encrypted ones come back
 * through {@link #reveal} alone, which the database records first.
 */
@Repository
public class QaLogRepository {

    /**
     * @param reads         how many times the question was opened
     * @param confidence    HIGH, MEDIUM, LOW or INSUFFICIENT
     * @param feedback      -1, +1, or null
     * @param refusalReason why the model's answer was refused (010_refusal_reason.sql); null when served
     */
    public record QuestionRow(long id, OffsetDateTime askedAt, String model, Boolean grounded, boolean refused,
                              String confidence, Integer latencyMs, List<String> retrievedIds,
                              List<String> citedIds, Integer feedback, String keyId, long reads,
                              String refusalReason) {}

    public record Access(long id, OffsetDateTime at, String actor, String actorName, long qaLogId, String reason) {}

    /** A row's encrypted columns, and the pii_access row that recorded handing them over. */
    public record Sealed(byte[] questionEnc, byte[] answerEnc, String keyId, long accessId) {}

    /** What one answered question leaves: the clear columns, and the encrypted ones. */
    public record NewRow(String[] retrievedIds, String[] citedIds, String model, boolean grounded, boolean refused,
                         int latencyMs, byte[] questionEnc, byte[] answerEnc, String keyId, String clientHash,
                         String confidence, String refusalReason) {}

    private final JdbcClient jdbc;

    public QaLogRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(NewRow r) {
        jdbc.sql("""
                        INSERT INTO qa_log (retrieved_ids, cited_ids, model, grounded, refused, latency_ms,
                                            question_enc, answer_enc, key_id, client_hash, confidence,
                                            refusal_reason)
                        VALUES (:retrievedIds, :citedIds, :model, :grounded, :refused, :latencyMs,
                                :questionEnc, :answerEnc, :keyId, :clientHash, :confidence,
                                :refusalReason)
                        """)
                .param("retrievedIds", r.retrievedIds()).param("citedIds", r.citedIds())
                .param("model", r.model()).param("grounded", r.grounded()).param("refused", r.refused())
                .param("latencyMs", r.latencyMs()).param("questionEnc", r.questionEnc())
                .param("answerEnc", r.answerEnc()).param("keyId", r.keyId())
                .param("clientHash", r.clientHash()).param("confidence", r.confidence())
                .param("refusalReason", r.refusalReason())
                .update();
    }

    /** Newest first, older than {@code before} when given. */
    public List<QuestionRow> list(Long before, boolean ungroundedOnly, int limit) {
        return jdbc.sql("""
                        SELECT q.id, q.asked_at, q.model, q.grounded, q.refused, q.confidence, q.latency_ms,
                               q.retrieved_ids, q.cited_ids, q.feedback, q.key_id, q.refusal_reason,
                               (SELECT count(*) FROM pii_access a WHERE a.qa_log_id = q.id) AS reads
                        FROM qa_log q
                        WHERE (CAST(:before AS bigint) IS NULL OR q.id < :before)
                          AND (NOT :ungrounded OR q.grounded IS NOT TRUE)
                        ORDER BY q.id DESC LIMIT :limit
                        """)
                .param("before", before).param("ungrounded", ungroundedOnly).param("limit", limit)
                .query((rs, n) -> new QuestionRow(rs.getLong("id"), rs.getObject("asked_at", OffsetDateTime.class),
                        rs.getString("model"), (Boolean) rs.getObject("grounded"), rs.getBoolean("refused"),
                        rs.getString("confidence"), (Integer) rs.getObject("latency_ms"),
                        strings(rs, "retrieved_ids"), strings(rs, "cited_ids"),
                        rs.getObject("feedback") == null ? null : rs.getInt("feedback"),
                        rs.getString("key_id"), rs.getLong("reads"), rs.getString("refusal_reason")))
                .list();
    }

    /** The key a row was written with; empty when there is no such row. */
    public Optional<String> keyIdOf(long id) {
        return jdbc.sql("SELECT key_id FROM qa_log WHERE id = :id").param("id", id)
                .query(String.class).optional();
    }

    /**
     * Records who read which row and why (pii_access), then returns its
     * ciphertext. The database refuses an actor that is not an active
     * super-admin (SQLSTATE 42501) and a missing row (P0002).
     */
    public Sealed reveal(String actor, long id, String reason) {
        return jdbc.sql("SELECT question_enc, answer_enc, key_id, access_id FROM reveal_question(:actor, :id, :reason)")
                .param("actor", actor).param("id", id).param("reason", reason)
                .query(Sealed.class).single();
    }

    /** Newest first, older than {@code before} when given. */
    public List<Access> access(Long before, int limit) {
        return jdbc.sql("""
                        SELECT a.id, a.at, a.actor, r.display_name AS actor_name, a.qa_log_id, a.reason
                        FROM pii_access a LEFT JOIN reviewer r ON r.username = a.actor
                        WHERE (CAST(:before AS bigint) IS NULL OR a.id < :before)
                        ORDER BY a.id DESC LIMIT :limit
                        """)
                .param("before", before).param("limit", limit)
                .query(Access.class).list();
    }

    /** Deletes questions past config qa_log_retention_days; returns how many. */
    public int purge() {
        Integer n = jdbc.sql("SELECT purge_qa_log()").query(Integer.class).single();
        return n == null ? 0 : n;
    }

    private static List<String> strings(ResultSet rs, String column) throws SQLException {
        Array a = rs.getArray(column);
        return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
    }
}
