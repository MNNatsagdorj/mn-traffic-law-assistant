package mn.police.assistant.tools;

import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import mn.police.assistant.chat.NumberWords;
import mn.police.assistant.chat.ToolLedger;
import mn.police.assistant.retrieval.Chunk;
import mn.police.assistant.retrieval.HybridRetriever;
import mn.police.assistant.tools.PenaltyRepository.Row;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    private final PenaltyRepository penalties;

    /**
     * app.review.gate — true: serve only rows an official signed off
     * (verified_at set, not rejected); requires 003_review.sql. false: serve
     * rows as parsed, as estimates. See application.yml for why both exist.
     */
    private final boolean gate;
    private final boolean official;

    /**
     * How much law text one tool call hands the model (app.retrieval.*). The
     * model reads every character again before it writes: on a GPU that is
     * cheap, on a CPU it is most of the wait, and a longer context also makes
     * every word it then writes slower. The profile "cpu" lowers these.
     */
    private final int searchHits;
    private final int hitChars;
    /** All the chunks of one getArticle together; 0 = the whole article. */
    private final int articleChars;

    public LawTools(HybridRetriever retriever, PenaltyRepository penalties, boolean gate, boolean official) {
        this(retriever, penalties, gate, official, 8, 1200, 0);
    }

    @Autowired
    public LawTools(HybridRetriever retriever, PenaltyRepository penalties,
                    @Value("${app.review.gate:true}") boolean gate,
                    @Value("${app.branding.official:false}") boolean official,
                    @Value("${app.retrieval.search-hits:8}") int searchHits,
                    @Value("${app.retrieval.hit-chars:1200}") int hitChars,
                    @Value("${app.retrieval.article-chars:0}") int articleChars) {
        if (searchHits < 1 || hitChars < 100 || articleChars < 0) {
            throw new IllegalArgumentException("app.retrieval: search-hits >= 1, hit-chars >= 100, article-chars >= 0");
        }
        this.retriever = retriever;
        this.penalties = penalties;
        this.gate = gate;
        this.official = official;
        this.searchHits = searchHits;
        this.hitChars = hitChars;
        this.articleChars = articleChars;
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
        return forModel(search(query, laws, toolContext));
    }

    /**
     * What searchLaw finds, in the law's words: what the page shows of it
     * (ChatService.conversation) and what a citation's quote is served from
     * (the ledger). The model is shown {@link #forModel} of it.
     */
    public List<SearchHit> search(String query, List<String> laws, ToolContext toolContext) {
        ToolLedger ledger = ToolLedger.of(toolContext);
        ledger.step(ToolLedger.Step.SEARCH);
        List<SearchHit> hits = retriever.search(query, laws, searchHits).stream()
                .map(c -> hit(c, excerpt(c.text(), query, hitChars)))
                .toList();
        hits.forEach(h -> ledger.sawChunk(h.chunkId(), h.text()));
        return hits;
    }

    /**
     * Hits as the model is shown them: every amount's number hidden
     * ({@link NumberWords#withoutAmounts}), the rest as the law has it. A
     * fine is calculatePenalty's to give, and with no row signed off it gives
     * none: the 4B then read the amount out of the provision ("тавин
     * нэгжтэй", "100 төгрөг" for a hundred units), and the answer was
     * refused, four times in five for one question (README item 49).
     */
    public static List<SearchHit> forModel(List<SearchHit> hits) {
        return hits.stream()
                .map(h -> new SearchHit(h.chunkId(), h.lawId(), h.article(), h.citation(),
                        NumberWords.withoutAmounts(h.text()), h.lastAmendedYear()))
                .toList();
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
        Map<String, Chunk> chunks = new LinkedHashMap<>();
        retriever.getArticle(law, article).forEach(c -> chunks.put(c.chunkId(), c));
        // Cited again after the budget: a cut chunk is cited by the parts left in it.
        List<SearchHit> hits = withinBudget(chunks.values().stream().map(c -> hit(c, c.text())).toList(),
                articleChars).stream()
                .map(h -> hit(chunks.get(h.chunkId()), h.text()))
                .toList();
        // In the law's words, amounts and all, which a quote is checked
        // against and served from; the model is shown them hidden.
        hits.forEach(h -> ledger.sawChunk(h.chunkId(), h.text()));
        return forModel(hits);
    }

    /** A chunk as the model is shown it: {@code shown} of its text, cited by the parts in that. */
    private static SearchHit hit(Chunk c, String shown) {
        return new SearchHit(c.chunkId(), c.lawId(), c.article(), c.citationOf(shown), shown, c.lastAmendedYear());
    }

    /** A chunk shorter than this is not worth starting once the budget is nearly spent. */
    private static final int MIN_PIECE = 200;

    /**
     * The chunks of an article, in order, until {@code budget} characters:
     * the one that crosses it is cut, the rest are left out. 0 = no budget.
     */
    static List<SearchHit> withinBudget(List<SearchHit> hits, int budget) {
        if (budget <= 0) return hits;
        List<SearchHit> out = new ArrayList<>();
        int left = budget;
        for (SearchHit h : hits) {
            if (h.text().length() <= left) {
                out.add(h);
                left -= h.text().length();
            } else {
                if (left >= MIN_PIECE || out.isEmpty()) {
                    out.add(new SearchHit(h.chunkId(), h.lawId(), h.article(), h.citation(),
                            cut(h.text(), Math.max(left, MIN_PIECE)), h.lastAmendedYear()));
                }
                break;
            }
        }
        return List.copyOf(out);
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
                    "Part (хэсэг) number within the article, e.g. '5': the number "
                    + "that opens the offence's line in the hit's text ('5.Жолооч:' "
                    + "is part 5). A hit's citation may name several parts "
                    + "('1–6 дахь хэсэг'): pick the one that describes the offence. "
                    + "Give it whenever the text shows one: without it the range "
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

        long mntPerUnit = penalties.mntPerUnit();

        String art = HybridRetriever.normalizeArticle(article);
        String p = normalizePart(art, part);
        List<Row> rows = penalties.rows(law, art, subj, p, gate);
        String served = subj;
        if (rows.isEmpty() && !"unknown".equals(subj)) {
            // The parser could not tell whom a sentence penalises for roughly
            // one row in eight (subject 'unknown'). For an estimate that is
            // better than silence; the subject in the result tells the model
            // to hedge.
            rows = penalties.rows(law, art, "unknown", p, gate);
            served = "unknown";
        }
        PenaltyRange result = rows.isEmpty() ? null : aggregate(rows, mntPerUnit, served);
        ledger.penalty(law, art, p, result, mntPerUnit);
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
    public static String normalizePart(String article, String part) {
        if (part == null || part.isBlank()) return null;
        String p = HybridRetriever.normalizeArticle(part.strip());
        if (article != null && p.startsWith(article + ".")) {
            p = p.substring(article.length() + 1);
        }
        Matcher m = PART_NUM.matcher(p);
        return m.find() ? m.group() : "";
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

    static String cut(String s, int chars) {
        return s.length() <= chars ? s : s.substring(0, chars) + "…";
    }

    /** The letters a word is matched by: Mongolian adds its endings to the stem (хасах, хасаж). */
    static final int STEM = 4;

    /** Where parts were left out of an excerpt. */
    static final String GAP = "…\n";

    /**
     * What the model is shown of a hit longer than {@code chars}: the line
     * before its first part (a sub-chunk's heading), then the parts that
     * share the most words with the query, in the order they are printed,
     * with {@link #GAP} where parts are left out. A word is matched by its
     * first {@link #STEM} letters, and a word fewer of the hit's parts hold
     * counts for more. When no part shares a word with the query, the hit's
     * opening, as before.
     *
     * <p>The opening alone hid what was found. Asked about drunk driving,
     * the search found Зөрчлийн тухай хууль 14.7:p1, then parts 1–6 in
     * 1,758 characters, and the cpu profile showed the model its first 700:
     * parts 1, 2 and 4. Part 5, the drunk-driving offence, started at
     * character 712. That law is now cut one part per chunk (README item
     * 40); the other laws' long articles are not.
     */
    static String excerpt(String text, String query, int chars) {
        if (text.length() <= chars) return text;
        List<Integer> starts = Chunk.partStarts(text);
        Set<String> asked = new java.util.LinkedHashSet<>(stems(String.join(" ", HybridRetriever.lexicalTerms(query))));
        if (starts.size() < 2 || asked.isEmpty()) return cut(text, chars);
        String head = text.substring(0, starts.get(0));
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) {
            parts.add(text.substring(starts.get(i), i + 1 < starts.size() ? starts.get(i + 1) : text.length()));
        }
        List<Set<String>> held = parts.stream().map(LawTools::stems).toList();
        double[] score = new double[parts.size()];
        for (String s : asked) {
            long holding = held.stream().filter(h -> h.contains(s)).count();
            if (holding == 0) continue;
            double weight = Math.log(1 + (double) parts.size() / holding);
            for (int i = 0; i < parts.size(); i++) if (held.get(i).contains(s)) score[i] += weight;
        }
        List<Integer> best = java.util.stream.IntStream.range(0, parts.size()).boxed()
                .filter(i -> score[i] > 0)
                .sorted((a, b) -> Double.compare(score[b], score[a]))
                .toList();
        if (best.isEmpty()) return cut(text, chars);
        boolean[] keep = new boolean[parts.size()];
        int used = head.length();
        for (int i : best) {
            int length = parts.get(i).length() + GAP.length();
            // The best part is shown even when it alone is over the limit.
            if (used + length > chars && used > head.length()) continue;
            keep[i] = true;
            used += length;
        }
        StringBuilder out = new StringBuilder(head);
        for (int i = 0; i < parts.size(); i++) {
            if (keep[i]) out.append(parts.get(i));
            else if (i == 0 || keep[i - 1]) out.append(GAP);
        }
        return cut(out.toString().strip(), chars);
    }

    /** The first {@link #STEM} letters of each word of {@code text} that has as many, lower-cased. */
    static Set<String> stems(String text) {
        Set<String> out = new java.util.HashSet<>();
        for (String w : text.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}]+")) {
            if (w.length() >= STEM) out.add(w.substring(0, STEM));
        }
        return out;
    }

    public record SearchHit(String chunkId, String lawId, String article,
                            String citation, String text, Integer lastAmendedYear) {}
}
