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
 *   <li>A money or duration figure written in digits in the prose fields
 *       (summary, steps, option text and cost, escalation) is one a tool
 *       returned. That is where an option's "costs 50 000₮" would otherwise
 *       bypass the structured check entirely.</li>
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

    // "5 ажлын өдөр", "15 хоног", "7–30 хоног", "1 жил", "2 долоо хоног".
    // Not after "оны" ("2026 оны 11 сарын 1" is a date, not a duration).
    private static final Pattern DURATION = Pattern.compile(
            "(?<!оны\\s)(?<![\\d.])(\\d+)(?:\\s*[-–—]\\s*(\\d+))?\\s*(?:ажлын\\s+)?"
                    + "(долоо\\s+хоног|хоног|өдөр|сар|жил)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    public static Result validate(AnswerContract a, ToolLedger ledger) {
        if (a == null) return Result.fail("unparseable model output");
        if (!a.isGrounded()) return Result.fail("no citation or confidence INSUFFICIENT");
        if (a.hasUncitedOptions()) return Result.fail("option without citation");

        Set<String> seen = ledger.chunkIds();
        for (Citation c : a.citations()) {
            if (c == null || c.chunkId() == null || !seen.contains(c.chunkId())) {
                return Result.fail("citation to a chunk no tool returned: "
                        + (c == null ? null : c.chunkId()));
            }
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

        return new Result(a.withSanctions(penalty, List.copyOf(deadlines)), null);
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
