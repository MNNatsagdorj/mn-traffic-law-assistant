package mn.police.assistant.chat;

import mn.police.assistant.chat.AnswerContract.Citation;
import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.AnswerContract.Option;
import mn.police.assistant.chat.AnswerContract.PenaltyRange;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Checks a model answer against what the tools returned during the request.
 *
 * <p>Every rule here turns a failure into a refusal rather than a warning. A
 * refusal costs the person a trip to the office; a wrong fine or a wrong
 * appeal window costs them money or the right to appeal, under a
 * service that told them otherwise.
 *
 * <ul>
 *   <li>Every cited chunk, and every chunk an option cites, was returned by a
 *       tool in this request.</li>
 *   <li>The penalty block equals a calculatePenalty result and is replaced by
 *       it; the deadline entries equal getDeadlines results and are replaced
 *       by them.</li>
 *   <li>A money or duration figure in the prose fields (summary, steps,
 *       option text and cost, escalation, a citation's "why relevant") is one
 *       a tool returned, whether it is written in digits ("400 нэгж") or in
 *       words as the law writes it ("дөрвөн зуун нэгж", {@link NumberWords}).
 *       That is where an option's "costs 50 000₮", or a fine read out of a
 *       neighbouring provision, would otherwise bypass the structured check
 *       entirely.</li>
 *   <li>Each of those prose fields is in Mongolian ({@link ScriptGuard}): a
 *       model drifting into Russian, English or Chinese mid-answer is
 *       refused, not served to someone who may not read it.</li>
 * </ul>
 *
 * <p>A citation is shown to the citizen as the law itself, so what it says
 * about the law is not left to the model either. These two are repairs, not
 * refusals, because the right value is known:
 *
 * <ul>
 *   <li>Its law and article are read from the chunk id (always
 *       {@code law:article[:part]}), whatever the model wrote next to it.</li>
 *   <li>Its quote is the model's only when it is, word for word, in the text
 *       the tool returned for that chunk; otherwise it is the opening of that
 *       text ({@link #opening}). A paraphrase in quotation marks would be
 *       read as the wording of the law. The model is no longer asked for a
 *       quote at all (ChatService.modelFormat), so the opening is the rule.</li>
 * </ul>
 */
public final class AnswerValidator {

    private AnswerValidator() {}

    public record Result(AnswerContract answer, String reason) {
        public boolean ok() { return reason == null; }

        static Result fail(String reason) { return new Result(null, reason); }
    }

    // "400 нэгж", "400 000 төгрөг", "400,000₮", "1.2 сая төгрөг"
    private static final Pattern MONEY = Pattern.compile(
            "(\\d{1,3}(?:[ .,'\u00a0]\\d{3})+|\\d+(?:[.,]\\d+)?)\\s*(сая|мянга\\S*)?\\s*(₮|төг|нэгж)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    // "5 ажлын өдөр", "ажлын 5 өдрийн дотор", "15 хоног", "7–30 хоног",
    // "1 жил", "2 долоо хоног".
    // Not after "оны" ("2026 оны 11 сарын 1" is a date, not a duration).
    private static final Pattern DURATION = Pattern.compile(
            "(?<!оны\\s)(?<![\\d.])(\\d+)(?:\\s*[-–—]\\s*(\\d+))?\\s*(?:ажлын\\s+)?"
                    + "(долоо\\s+хоног|хоног|өдөр|өдр|сар|жил)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    public static Result validate(AnswerContract a, ToolLedger ledger) {
        if (a == null) return Result.fail("unparseable model output");
        if (!a.isGrounded()) return Result.fail("no citation or confidence INSUFFICIENT");
        if (a.hasUncitedOptions()) return Result.fail("option without citation");

        Set<String> seen = ledger.chunkIds();
        List<Citation> citations = new ArrayList<>();
        for (Citation c : a.citations()) {
            if (c == null || c.chunkId() == null || !seen.contains(c.chunkId())) {
                return Result.fail("citation to a chunk no tool returned: "
                        + (c == null ? null : c.chunkId()));
            }
            citations.add(asRecorded(c, ledger));
        }
        for (Option o : nullSafe(a.options())) {
            for (String id : o.citationChunkIds()) {
                if (!seen.contains(id)) {
                    return Result.fail("option cites a chunk no tool returned: " + id);
                }
            }
            if (o.deadlineId() != null && !ledger.knowsDeadline(o.deadlineId())) {
                return Result.fail("option links an unknown deadline: " + o.deadlineId());
            }
        }

        PenaltyRange penalty = null;
        if (a.penalty() != null) {
            penalty = ledger.matchPenalty(a.penalty()).orElse(null);
            if (penalty == null) return Result.fail("penalty not returned by calculatePenalty");
        }

        List<Deadline> deadlines = new ArrayList<>();
        for (Deadline d : nullSafe(a.deadlines())) {
            Deadline recorded = ledger.matchDeadline(d).orElse(null);
            if (recorded == null) {
                return Result.fail("deadline not returned by getDeadlines: "
                        + d.value() + " " + d.unit());
            }
            if (!deadlines.contains(recorded)) deadlines.add(recorded);
        }

        String prose = proseFigures(a, ledger);
        if (prose != null) return Result.fail(prose);
        for (String text : proseFields(a)) {
            String drift = ScriptGuard.problem(text);
            if (drift != null) return Result.fail("not Mongolian: " + drift);
        }

        return new Result(a.withSanctions(penalty, List.copyOf(deadlines))
                .withCitations(List.copyOf(citations)), null);
    }

    /**
     * The citation with its law and article taken from the chunk id, and as
     * its quote the model's only when it is the returned text verbatim, else
     * the opening of that text.
     */
    static Citation asRecorded(Citation c, ToolLedger ledger) {
        String[] id = c.chunkId().split(":", 3);
        boolean wellFormed = id.length >= 2 && !id[0].isBlank() && !id[1].isBlank();
        String text = ledger.chunkText(c.chunkId()).orElse(null);
        String quote = verbatim(c.quote(), text) ? c.quote().strip() : opening(text);
        return new Citation(c.chunkId(),
                wellFormed ? id[0] : c.lawId(),
                wellFormed ? id[1] : c.article(),
                quote, c.whyRelevant());
    }

    /** Characters of a provision shown under a citation the model did not quote. */
    static final int OPENING_CHARS = 280;
    /** The line the loader puts before a chunk: "7.3 дугаар зүйл. …", "Нэг. Нийтлэг үндэслэл > 1.2". */
    private static final Pattern HEADING_LINE = Pattern.compile("(?:дугаар|дүгээр) зүйл\\.|\\S > \\S");

    /**
     * The start of the text a tool returned for a chunk, cut at a word near
     * {@link #OPENING_CHARS}: the law's own words by construction, written by
     * no model. The model is not asked to quote (copying provisions out was
     * most of what it wrote, minutes of it on a CPU). The heading line is left
     * out: the citation's label already names the article. Null when no text
     * was returned for the chunk.
     */
    static String opening(String text) {
        if (text == null || text.isBlank()) return null;
        String body = text.strip();
        int nl = body.indexOf('\n');
        if (nl > 0 && HEADING_LINE.matcher(body.substring(0, nl)).find()) body = body.substring(nl + 1).strip();
        if (body.isEmpty()) return null;
        if (body.length() <= OPENING_CHARS) return body;
        int cut = body.lastIndexOf(' ', OPENING_CHARS);
        return body.substring(0, cut > OPENING_CHARS / 2 ? cut : OPENING_CHARS).strip() + "…";
    }

    // The model's way of leaving words out of a quotation.
    private static final Pattern ELLIPSIS = Pattern.compile("…|\\.{3,}");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final String QUOTE_MARKS = "«»“”„\"'‘’";
    /** Shorter than this, "verbatim" proves nothing: any two letters are in every article. */
    private static final int MIN_QUOTE_CHARS = 12;

    /**
     * True when every piece of {@code quote} (the parts between ellipses,
     * without surrounding quotation marks) occurs in {@code text}, in the
     * order quoted, comparing with whitespace collapsed: the corpus breaks
     * lines where the page did. In order, because pieces rearranged around an
     * ellipsis can say what the provision does not.
     */
    static boolean verbatim(String quote, String text) {
        if (quote == null || text == null) return false;
        String hay = squash(text);
        int matched = 0;
        int from = 0;
        for (String piece : ELLIPSIS.split(quote)) {
            String p = squash(unquote(piece));
            if (p.isEmpty()) continue;
            int at = hay.indexOf(p, from);
            if (at < 0) return false;
            from = at + p.length();
            matched += p.length();
        }
        return matched >= MIN_QUOTE_CHARS;
    }

    private static String squash(String s) {
        return SPACE.matcher(s).replaceAll(" ").strip();
    }

    private static String unquote(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (Character.isWhitespace(s.charAt(start)) || QUOTE_MARKS.indexOf(s.charAt(start)) >= 0)) start++;
        while (end > start && (Character.isWhitespace(s.charAt(end - 1)) || QUOTE_MARKS.indexOf(s.charAt(end - 1)) >= 0)) end--;
        return s.substring(start, end);
    }

    /** Null when every figure in the prose traces to a tool result. */
    static String proseFigures(AnswerContract a, ToolLedger ledger) {
        Set<BigDecimal> units = new HashSet<>();
        Set<BigDecimal> money = new HashSet<>();
        Set<BigDecimal> durations = new HashSet<>();
        units.add(BigDecimal.ONE);
        ledger.mntPerUnit().ifPresent(m -> money.add(BigDecimal.valueOf(m)));
        for (PenaltyRange p : ledger.penalties()) {
            addInt(units, p.unitsMin());
            addInt(units, p.unitsMax());
            addLong(money, p.mntMin());
            addLong(money, p.mntMax());
            addInt(durations, p.detentionDaysMin());
            addInt(durations, p.detentionDaysMax());
            for (Integer months : new Integer[]{p.licenceMonthsMin(), p.licenceMonthsMax()}) {
                addInt(durations, months);
                if (months != null && months % 12 == 0) addInt(durations, months / 12);
            }
        }
        for (Deadline d : ledger.deadlines()) addInt(durations, d.value());

        for (String text : proseFields(a)) {
            Matcher m = MONEY.matcher(text);
            while (m.find()) {
                BigDecimal v = amount(m.group(1), m.group(2));
                boolean isUnits = m.group(3).equalsIgnoreCase("нэгж");
                if (v == null || !(isUnits ? units : money).contains(v)) {
                    return "figure in text not returned by calculatePenalty: " + m.group();
                }
            }
            Matcher d = DURATION.matcher(text);
            while (d.find()) {
                for (int g = 1; g <= 2; g++) {
                    if (d.group(g) != null && !durations.contains(new BigDecimal(d.group(g)))) {
                        return "duration in text not returned by a tool: " + d.group();
                    }
                }
            }
            // The same figures written out, as the law writes them.
            for (NumberWords.Figure f : NumberWords.figures(text)) {
                BigDecimal v = BigDecimal.valueOf(f.value());
                switch (f.kind()) {
                    case UNITS, MONEY -> {
                        if (!(f.kind() == NumberWords.Kind.UNITS ? units : money).contains(v)) {
                            return "figure in text not returned by calculatePenalty: " + f.words();
                        }
                    }
                    case DURATION -> {
                        if (!durations.contains(v)) {
                            return "duration in text not returned by a tool: " + f.words();
                        }
                    }
                }
            }
        }
        return null;
    }

    private static List<String> proseFields(AnswerContract a) {
        List<String> out = new ArrayList<>();
        Stream.of(a.situationSummary(), a.escalation()).forEach(s -> { if (s != null) out.add(s); });
        nullSafe(a.immediateSteps()).forEach(s -> { if (s != null) out.add(s); });
        for (Option o : nullSafe(a.options())) {
            Stream.of(o.labelMn(), o.descriptionMn(), o.costMn())
                    .forEach(s -> { if (s != null) out.add(s); });
        }
        // A quote is checked against the law's own text instead (asRecorded).
        nullSafe(a.citations()).forEach(c -> { if (c.whyRelevant() != null) out.add(c.whyRelevant()); });
        return out;
    }

    private static BigDecimal amount(String digits, String scale) {
        try {
            BigDecimal v;
            if (scale != null) {
                v = new BigDecimal(digits.replace(',', '.').replaceAll("[ '\u00a0]", ""));
                v = v.multiply(BigDecimal.valueOf(scale.toLowerCase().startsWith("сая") ? 1_000_000 : 1_000));
            } else {
                v = new BigDecimal(digits.replaceAll("[ .,'\u00a0]", ""));
            }
            return v.stripTrailingZeros().setScale(0, java.math.RoundingMode.UNNECESSARY);
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    private static void addInt(Set<BigDecimal> s, Integer v) { if (v != null) s.add(BigDecimal.valueOf(v)); }

    private static void addLong(Set<BigDecimal> s, Long v) { if (v != null) s.add(BigDecimal.valueOf(v)); }

    private static <T> List<T> nullSafe(List<T> l) {
        return l == null ? List.of() : l.stream().filter(java.util.Objects::nonNull).toList();
    }
}
