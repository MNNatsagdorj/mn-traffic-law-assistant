package mn.police.assistant.tools;

import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.ToolLedger;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Procedural tools — the core of the advice product.
 *
 * <p>Deadlines are served from the parsed table rather than read out of article
 * prose for the same reasons fines are: the durations are spelled out in
 * Mongolian number-words, "долоо хоног" is a lexical unit meaning week rather
 * than the number seven, and working days are not calendar days. Any of those
 * misread by a model produces a date that is wrong by days.
 *
 * <p>As with penalties, app.review.gate decides whether only official-signed
 * rows are served (default) or everything as parsed, labelled as estimates.
 * A deadline whose trigger_event is null is still returned; the contract
 * requires the UI to render that as "confirm the start date with the office",
 * never to hide it.
 */
@Component
public class ProcedureTools {

    /** Must match the deadline_kind enum in 002_deadlines.sql. */
    private static final Set<String> KINDS = Set.of(
            "appeal", "pay_fine", "notify_insurer", "report_accident",
            "register_vehicle", "submit_document", "other");

    /**
     * Laws searched when the model names none: the administrative path a
     * traffic matter actually takes. Without this scope, getDeadlines('appeal')
     * led with the Civil Procedure Code's 3-day appeal windows, ahead of the
     * 5-working-day window for contesting a traffic fine. Civil, criminal and
     * anti-corruption deadlines are returned when asked for by law id.
     */
    static final List<String> TRAFFIC_LAWS = List.of(
            "zorchil_shalgan", "zorchil", "zamiin_ab", "durem", "daatgal", "avto_teever");

    private final JdbcClient jdbc;
    /** Same switch as LawTools: serve only official-signed rows when true. */
    private final boolean gate;

    public ProcedureTools(JdbcClient jdbc,
                          @Value("${app.review.gate:true}") boolean gate) {
        this.jdbc = jdbc;
        this.gate = gate;
    }

    @Tool(description = """
            Get the filing and payment deadlines that apply to a situation.
            Call this for ANY question about a fine, an appeal, an accident or a
            registration — even when the user did not ask about timing. Someone
            who asks only what a fine costs still needs to know their appeal
            window, and missing it is worse than paying too much.
            kind: appeal, pay_fine, notify_insurer, report_accident,
            register_vehicle, submit_document.
            Without a law id this searches the traffic-offence laws only. Pass
            law='irgenii_heregt' for a civil court claim (e.g. damages after an
            accident) or law='eruugiin' for a criminal case.
            Present every deadline as an estimate read from the law text, state
            whether it is in working days or calendar days, and if the trigger
            event is missing tell the person to confirm the start date with the
            office. Cite the returned chunkId; link an option to a deadline by
            its id.""")
    public List<Deadline> getDeadlines(
            @ToolParam(description = "Deadline kind") String kind,
            @ToolParam(required = false, description = "Optional law id filter")
            String law,
            ToolContext toolContext) {
        ToolLedger ledger = ToolLedger.of(toolContext);
        ledger.step(ToolLedger.Step.DEADLINES);
        if (kind == null || !KINDS.contains(kind.trim())) {
            return List.of();   // model-chosen string; never let it reach the CAST
        }
        String[] laws = law == null || law.isBlank()
                ? TRAFFIC_LAWS.toArray(String[]::new)
                : new String[]{law.trim()};
        List<Deadline> out = jdbc.sql("""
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
                .param("kind", kind.trim())
                .param("laws", laws)
                .param("gate", gate)
                .query((rs, n) -> new Deadline(rs.getLong(1), rs.getString(2),
                        rs.getInt(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8)))
                .list();
        ledger.deadlines(out);
        return out;
    }

    @Tool(description = """
            Get a step-by-step procedure written from published guidance and
            reviewed by a second person. Prefer this over composing steps
            yourself from article text: some of what people most need to know
            (which office, which documents to bring) appears in no law and
            cannot be retrieved. Returns nothing if no reviewed procedure exists
            — in that case say so rather than inventing the steps. Cite the
            returned citationChunkIds.""")
    public List<Procedure> getProcedure(
            @ToolParam(description = "Topic in Mongolian, e.g. 'торгууль эсэргүүцэх'")
            String topic,
            ToolContext toolContext) {
        ToolLedger ledger = ToolLedger.of(toolContext);
        ledger.step(ToolLedger.Step.PROCEDURE);
        List<Procedure> out = jdbc.sql("""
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
        out.forEach(p -> ledger.sawChunks(p.citationChunkIds()));
        return out;
    }

    private static List<String> strings(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
    }

    public record Procedure(String id, String topicMn, String summaryMn,
                            String stepsJson, String officeNoteMn,
                            List<String> citationChunkIds) {}
}
