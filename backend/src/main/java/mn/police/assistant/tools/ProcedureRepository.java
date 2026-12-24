package mn.police.assistant.tools;

import mn.police.assistant.chat.AnswerContract.Deadline;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

/**
 * Every query behind procedural advice: the deadlines parsed from the law
 * (002_deadlines.sql) and the reviewed step-by-step procedures.
 */
@Repository
public class ProcedureRepository {

    public record Procedure(String id, String topicMn, String summaryMn,
                            String stepsJson, String officeNoteMn,
                            List<String> citationChunkIds) {}

    private final JdbcClient jdbc;

    public ProcedureRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /**
     * The deadlines of one kind in the given laws, at most 12. A rejected row
     * is never returned.
     *
     * @param kind         a deadline_kind value (002_deadlines.sql); anything else fails the CAST
     * @param verifiedOnly only rows an official signed off (app.review.gate)
     */
    public List<Deadline> deadlines(String kind, List<String> laws, boolean verifiedOnly) {
        return jdbc.sql("""
                SELECT d.id, d.kind::TEXT, d.duration_value, d.duration_unit,
                       d.day_basis::TEXT, d.trigger_event,
                       cc.text AS consequence, d.chunk_id
                FROM deadline d
                LEFT JOIN chunk cc ON cc.chunk_id = d.consequence_chunk_id
                WHERE d.kind = CAST(:kind AS deadline_kind)
                  AND d.law_id = ANY(:laws)
                  AND d.rejected_at IS NULL
                  AND (NOT :gate OR d.verified_at IS NOT NULL)
                -- Shortest window first, compared in days: '1 month' is not
                -- shorter than '5 days', and 5 working days outlast 5 calendar days.
                ORDER BY d.duration_value
                         * CASE d.duration_unit WHEN 'day' THEN 1 WHEN 'week' THEN 7
                                                WHEN 'month' THEN 30 ELSE 365 END
                         * CASE WHEN d.day_basis = 'working' THEN 1.4 ELSE 1 END,
                         d.id
                LIMIT 12
                """)
                .param("kind", kind)
                .param("laws", laws.toArray(String[]::new))
                .param("gate", verifiedOnly)
                .query((rs, n) -> new Deadline(rs.getLong(1), rs.getString(2),
                        rs.getInt(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8)))
                .list();
    }

    /**
     * The kinds of the deadlines these provisions set, in the given laws, but
     * "other", in the enum's order; a rejected row counts for none.
     *
     * @param verifiedOnly only rows an official signed off (app.review.gate)
     */
    public List<String> kindsIn(List<String> chunkIds, List<String> laws, boolean verifiedOnly) {
        return jdbc.sql("""
                SELECT DISTINCT d.kind
                FROM deadline d
                WHERE d.chunk_id = ANY(:ids)
                  AND d.law_id = ANY(:laws)
                  AND d.kind <> 'other'
                  AND d.rejected_at IS NULL
                  AND (NOT :gate OR d.verified_at IS NOT NULL)
                ORDER BY d.kind
                """)
                .param("ids", chunkIds.toArray(String[]::new))
                .param("laws", laws.toArray(String[]::new))
                .param("gate", verifiedOnly)
                .query((rs, n) -> rs.getString(1))
                .list();
    }

    /** Reviewed procedures whose topic resembles {@code topic}, closest first, at most 3. */
    public List<Procedure> reviewed(String topic) {
        return jdbc.sql("""
                SELECT id, topic_mn, summary_mn, steps_mn::TEXT, office_note_mn,
                       citation_chunk_ids
                FROM procedure
                WHERE reviewed_at IS NOT NULL
                  AND topic_mn %> :topic
                ORDER BY word_similarity(:topic, topic_mn) DESC
                LIMIT 3
                """)
                .param("topic", topic)
                .query((rs, n) -> new Procedure(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5),
                        strings(rs.getArray(6))))
                .list();
    }

    private static List<String> strings(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
    }
}
