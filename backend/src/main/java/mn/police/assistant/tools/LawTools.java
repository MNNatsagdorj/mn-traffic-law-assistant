package mn.police.assistant.tools;

import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import mn.police.assistant.chat.ToolLedger;
import mn.police.assistant.retrieval.HybridRetriever;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tool surface exposed to the model.
 *
 * <p>Deliberately small and closed. This is not an open ReAct agent: the model
 * chooses among four fixed operations, and the two that produce numbers or
 * citations are pure SQL. A free-roaming agent over legal text produces
 * confident, well-formatted, wrong answers about people's court dates.
 *
 * <p>Every tool records what it returned in the request's {@link ToolLedger};
 * the answer is checked against that record before anyone sees it.
 */
@Component
public class LawTools {

    /** Must match the penalty_subject enum in init.sql. */
    private static final Set<String> SUBJECTS =
            Set.of("individual", "legal_entity", "permit_holder", "unknown");

    /** Must match LAWS in fetch_legalinfo.py. */
    static final String LAW_IDS =
            "zorchil, zorchil_shalgan, zamiin_ab, durem, eruugiin, daatgal, "
            + "irgenii, avto_teever, avliga, irgenii_heregt";

    /** A part number as printed: "5", "5.3", "12¹.1". */
    private static final Pattern PART_NUM =
            Pattern.compile("^[0-9⁰¹²³⁴⁵⁶⁷⁸⁹]+(?:\\.[0-9⁰¹²³⁴⁵⁶⁷⁸⁹]+)*");

    /**
     * Disclaimer for the independent-tool regime (app.branding.official=false):
     * no police branding, fines and deadlines are estimates. AnswerContract
     * copies the active disclaimer into its {@code disclaimer} field; do not
     * let the model paraphrase it.
     */
    public static final String DISCLAIMER_MN =
            "Энэ үйлчилгээ нь Цагдаагийн байгууллагын албан ёсны үйлчилгээ биш "
            + "бөгөөд хуулийн зөвлөгөө өгөхгүй. Торгуулийн хэмжээ нь хуулийн эх "
            + "бичвэрт үндэслэсэн тооцоолол бөгөөд эцсийн шийдвэрийг эрх бүхий "
            + "албан тушаалтан, эсхүл шүүх гаргана. Албан ёсны мэдээллийг замын "
            + "цагдаагийн байгууллагаас лавлана уу.";

    /**
     * Disclaimer for the official regime (app.branding.official=true): the
     * service speaks for the traffic police, amounts and windows come from
     * rows an official signed off, and it is still information, not a ruling
     * on anyone's case.
     */
    public static final String DISCLAIMER_OFFICIAL_MN =
            "Энэ хариулт нь замын цагдаагийн байгууллагын лавлагааны шинжтэй "
            + "мэдээлэл бөгөөд тодорхой хэрэгт хамаарах хууль зүйн зөвлөгөө биш. "
            + "Торгууль, хугацааны мэдээлэл нь эрх бүхий албан тушаалтны хянан "
            + "баталгаажуулсан хуулийн заалтад үндэслэсэн. Таны хэргийн эцсийн "
            + "шийдвэрийг хэргийг шийдвэрлэх эрх бүхий албан тушаалтан, эсхүл "
            + "шүүх гаргана.";

    private final HybridRetriever retriever;
    private final JdbcClient jdbc;

    /**
     * app.review.gate — true: serve only rows an official signed off
     * (verified_at set, not rejected); requires 003_review.sql. false: serve
     * rows as parsed, as estimates. See application.yml for why both exist.
     */
    private final boolean gate;
    private final boolean official;

    public LawTools(HybridRetriever retriever, JdbcClient jdbc,
                    @Value("${app.review.gate:true}") boolean gate,
                    @Value("${app.branding.official:false}") boolean official) {
        this.retriever = retriever;
        this.jdbc = jdbc;
        this.gate = gate;
        this.official = official;
    }

    public String disclaimer() {
        return official ? DISCLAIMER_OFFICIAL_MN : DISCLAIMER_MN;
    }

    public boolean gated() { return gate; }

    @Tool(description = """
            Search Mongolian traffic law. Pass a query in FORMAL LEGAL Mongolian,
            not the user's colloquial words: search for 'зам тээврийн осол', not
            'машин мөргөлдсөн'. Returns article text with chunk ids that must be
            cited. Call this before answering any legal question.""")
    public List<SearchHit> searchLaw(
            @ToolParam(description = "Query in formal legal Mongolian")
            String query,
            @ToolParam(required = false, description =
                    "Optional law filter, any of: " + LAW_IDS)
            List<String> laws,
            ToolContext toolContext) {
        ToolLedger ledger = ToolLedger.of(toolContext);
        ledger.step(ToolLedger.Step.SEARCH);
        List<SearchHit> hits = retriever.search(query, laws, 8).stream()
                .map(c -> new SearchHit(c.chunkId(), c.lawId(), c.article(),
                        c.citation(), truncate(c.text()), c.lastAmendedYear()))
                .toList();
        ledger.sawChunks(hits.stream().map(SearchHit::chunkId).toList());
        return hits;
    }

    @Tool(description = """
            Fetch one article by exact number, e.g. law='zorchil', article='14.7'.
            Use when the user names an article or when a search hit needs its
            full text. This is an exact lookup, not a similarity search.""")
    public List<SearchHit> getArticle(
            @ToolParam(description = "Law id") String law,
            @ToolParam(description = "Article number such as 14.7. Articles inserted "
                    + "by amendment carry a superscript: write 12¹ as 12^1")
            String article,
            ToolContext toolContext) {
        ToolLedger ledger = ToolLedger.of(toolContext);
        ledger.step(ToolLedger.Step.ARTICLE);
        List<SearchHit> hits = retriever.getArticle(law, article).stream()
                .map(c -> new SearchHit(c.chunkId(), c.lawId(), c.article(),
                        c.citation(), c.text(), c.lastAmendedYear()))
                .toList();
        ledger.sawChunks(hits.stream().map(SearchHit::chunkId).toList());
        return hits;
    }

    /**
     * Fine amounts come from here or they do not get stated.
     *
     * <p>Three reasons this is not left to the model. Amounts in Зөрчлийн тухай
     * хууль are spelled out as Mongolian number-words ("арван таван нэгжтэй
     * тэнцэх хэмжээний төгрөг"), which models misread. They are denominated in
     * нэгж, so the төгрөг figure depends on a statutory multiplier that changes
     * independently of the law text. And individuals and legal entities are
     * penalised at different rates in the same sentence, which is easy to
     * conflate.
     *
     * <p>With app.review.gate=true (default, per the later institutional
     * answer) only rows an official signed off on the review desk are served,
     * and a rejected row is never served; until the desk has been used the
     * tool returns null and the model says it cannot state the amount. With
     * the gate off the range is served exactly as parsed and the answer must
     * call it an estimate. Either way the figure is the law's number times
     * the statutory unit, never a model's reading of number-words.
     */
    @Tool(description = """
            Estimate the penalty for an article. Returns the unit-count range the
            law prescribes, its MNT equivalent, any driving-licence deprivation
            that comes with the fine (licenceMonthsMin/Max; licenceDeprived with
            no months means the law states no term) and any detention the law
            gives as the alternative to the fine (detentionDaysMin/Max). You
            MUST call this before stating any fine amount, and you MUST NOT state
            an amount that this tool did not return — never read a figure out of
            article text and never do the arithmetic yourself. Present the
            result as an estimate (тооцоолсон хэмжээ): the actual fine is decided
            by the officer or court handling the case, not by this service. If
            the returned subject is 'unknown', say the law text does not make
            clear whether the amount applies to a person or an organisation.""")
    public PenaltyRange calculatePenalty(
            @ToolParam(description = "Law id") String law,
            @ToolParam(description = "Article number") String article,
            @ToolParam(description = "'individual' or 'legal_entity'") String subject,
            @ToolParam(required = false, description =
                    "Part (хэсэг) number within the article, e.g. '5'. Give it "
                    + "whenever the search hit shows one: without it the range "
                    + "spans every offence in the article. Items of a part "
                    + "(5.1, 5.2, 5.3) are included when you give the part.")
            String part,
            ToolContext toolContext) {
        ToolLedger ledger = ToolLedger.of(toolContext);
        ledger.step(ToolLedger.Step.PENALTY);

        // The model chose this string; an unknown value must not become a
        // CAST failure that surfaces as a stack trace in the tool result.
        String subj = (subject == null || subject.isBlank()) ? "individual" : subject.trim();
        if (!SUBJECTS.contains(subj)) {
            return new PenaltyRange(null, null, null, null, false, null, null,
                    null, null, subj, false);
        }

        // Newest rate that is already in force. A future-dated row (a unit
        // change enacted but not yet effective) must not be served early.
        long mntPerUnit = Long.parseLong(jdbc
                .sql("SELECT value FROM config WHERE key='mnt_per_unit' "
                   + "AND valid_from <= CURRENT_DATE "
                   + "ORDER BY valid_from DESC LIMIT 1")
                .query(String.class).single());

        String art = HybridRetriever.normalizeArticle(article);
        String p = normalizePart(art, part);
        List<Row> rows = fetchRows(law, art, subj, p);
        String served = subj;
        if (rows.isEmpty() && !"unknown".equals(subj)) {
            // The parser could not tell whom a sentence penalises for roughly
            // one row in eight (subject 'unknown'). For an estimate that is
            // better than silence; the subject in the result tells the model
            // to hedge.
            rows = fetchRows(law, art, "unknown", p);
            served = "unknown";
        }
        PenaltyRange result = rows.isEmpty() ? null : aggregate(rows, mntPerUnit, served);
        ledger.penalty(result, mntPerUnit);
        return result;
    }

    static PenaltyRange aggregate(List<Row> rows, long mntPerUnit, String served) {
        // Informational only: true when someone has signed off every row.
        boolean allVerified = rows.stream().allMatch(Row::verified);

        int min = rows.stream().mapToInt(Row::units).min().orElseThrow();
        int max = rows.stream().mapToInt(Row::units).max().orElseThrow();

        // Licence: a row that says "up to" (no lower bound) or names no term
        // at all makes the combined bound unknown rather than optimistic.
        List<Row> lic = rows.stream().filter(Row::licenceDeprived).toList();
        Integer licMin = lic.isEmpty() || lic.stream().anyMatch(r -> r.licenceMin() == null)
                ? null : lic.stream().mapToInt(Row::licenceMin).min().getAsInt();
        Integer licMax = lic.isEmpty() || lic.stream().anyMatch(r -> r.licenceMax() == null)
                ? null : lic.stream().mapToInt(Row::licenceMax).max().getAsInt();

        Integer detMin = rows.stream().map(Row::detentionMin).filter(Objects::nonNull)
                .min(Integer::compareTo).orElse(null);
        Integer detMax = rows.stream().map(Row::detentionMax).filter(Objects::nonNull)
                .max(Integer::compareTo).orElse(null);

        return new PenaltyRange(min, max, min * mntPerUnit, max * mntPerUnit,
                !lic.isEmpty(), licMin, licMax, detMin, detMax, served, allVerified);
    }

    /**
     * The part as stored in penalty.part, or null for "any part".
     *
     * <p>penalty.part is the item a fine was read from, and in list-shaped
     * parts that is the last item: "5.Жолооч: 5.1. ...; 5.2. ...; 5.3. ... бол
     * ... торгоно" stores the drunk-driving fine under '5.3'. A citizen, the
     * citation and the model all call that "part 5", so a part matches itself
     * and its items. The model also writes "14.7.5" or "5 дахь хэсэг"; both
     * reduce to "5". Anything else becomes "" and matches nothing.
     */
    static String normalizePart(String article, String part) {
        if (part == null || part.isBlank()) return null;
        String p = HybridRetriever.normalizeArticle(part.strip());
        if (article != null && p.startsWith(article + ".")) {
            p = p.substring(article.length() + 1);
        }
        Matcher m = PART_NUM.matcher(p);
        return m.find() ? m.group() : "";
    }

    private List<Row> fetchRows(String law, String article, String subj, String part) {
        return jdbc.sql("""
                SELECT unit_count, licence_deprived, licence_months_min,
                       licence_months_max, detention_days_min, detention_days_max,
                       (verified_at IS NOT NULL) AS verified
                FROM penalty
                WHERE law_id=:law AND article=:article AND subject=CAST(:subj AS penalty_subject)
                  AND (:anyPart OR part = :part OR starts_with(part, :part || '.'))
                  AND rejected_at IS NULL
                  AND (NOT :gate OR verified_at IS NOT NULL)
                """)
                .param("law", law).param("article", article)
                .param("subj", subj)
                .param("anyPart", part == null)
                .param("part", part == null ? "" : part)
                .param("gate", gate)
                .query((rs, n) -> new Row(rs.getInt(1), rs.getBoolean(2),
                        (Integer) rs.getObject(3), (Integer) rs.getObject(4),
                        (Integer) rs.getObject(5), (Integer) rs.getObject(6),
                        rs.getBoolean(7)))
                .list();
    }

    @Tool(description = """
            Call when the question is outside traffic law, when retrieval found
            nothing relevant, or when the person describes injury, death, or an
            ongoing emergency. Returns official contact guidance.""")
    public String escalateToHuman(
            @ToolParam(description = "Short reason for escalation") String reason,
            ToolContext toolContext) {
        ToolLedger.of(toolContext).step(ToolLedger.Step.ESCALATE);
        return "ESCALATE: " + reason
                + " | Instruct the user in Mongolian to contact the traffic "
                + "police office directly. Do not attempt a legal answer.";
    }

    private static String truncate(String s) {
        return s.length() <= 1200 ? s : s.substring(0, 1200) + "…";
    }

    public record SearchHit(String chunkId, String lawId, String article,
                            String citation, String text, Integer lastAmendedYear) {}

    record Row(int units, boolean licenceDeprived, Integer licenceMin, Integer licenceMax,
               Integer detentionMin, Integer detentionMax, boolean verified) {}
}
