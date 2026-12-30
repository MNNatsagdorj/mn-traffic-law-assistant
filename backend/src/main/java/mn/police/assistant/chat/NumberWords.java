package mn.police.assistant.chat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Figures written out in words. The law writes every fine this way ("хүнийг
 * хорин нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно"), so a model that reads an
 * amount out of a provision, instead of asking calculatePenalty, repeats it
 * in words, where a check for digits does not see it.
 *
 * <p>Only number-words that stand directly before a unit are read: "хорин
 * нэгж", "дөрвөн зуун мянган төгрөг", "ажлын таван өдөр", "долоогоос гуч
 * хоног". A number-word anywhere else ("нэг талаас", "хоёр жолооч") is not a
 * figure whose meaning is known here.
 */
public final class NumberWords {

    private NumberWords() {}

    enum Kind { UNITS, MONEY, DURATION }

    /**
     * What is counted, how many, the words it was read from, and of a
     * duration its unit: "day", "week", "month" or "year" (null for an
     * amount), as getDeadlines writes them.
     */
    record Figure(Kind kind, long value, String words, String unit) {}

    private static final Map<String, Integer> SMALL = new HashMap<>();
    private static final Set<String> HUNDRED = Set.of("зуу", "зуун");
    private static final Map<String, Long> BIG = Map.of(
            "мянга", 1_000L, "мянган", 1_000L, "сая", 1_000_000L, "тэрбум", 1_000_000_000L);
    /** "From N": the lower end of a range, mapped to the plain number-word. */
    private static final Map<String, String> FROM = new HashMap<>();
    private static final Set<String> TENS = Set.of(
            "арван", "хорин", "гучин", "дөчин", "тавин", "жаран", "далан", "наян", "ерэн");

    static {
        small(1, "нэг", "нэгэн", "нэгээс");
        small(2, "хоёр", null, "хоёроос");
        small(3, "гурав", "гурван", "гурваас");
        small(4, "дөрөв", "дөрвөн", "дөрвөөс");
        small(5, "тав", "таван", "таваас");
        small(6, "зургаа", "зургаан", "зургаагаас");
        small(7, "долоо", "долоон", "долоогоос");
        small(8, "найм", "найман", "наймаас");
        small(9, "ес", "есөн", "есөөс");
        small(10, "арав", "арван", "арваас");
        small(20, "хорь", "хорин", "хориос");
        small(30, "гуч", "гучин", "гучаас");
        small(40, "дөч", "дөчин", "дөчөөс");
        small(50, "тавь", "тавин", "тавиас");
        small(60, "жар", "жаран", "жараас");
        small(70, "дал", "далан", "далаас");
        small(80, "ная", "наян", "наяас");
        small(90, "ер", "ерэн", "ерээс");
        FROM.put("зуугаас", "зуу");
        FROM.put("зуунаас", "зуу");
        FROM.put("мянгаас", "мянга");
    }

    private static void small(int value, String plain, String beforeANoun, String from) {
        SMALL.put(plain, value);
        if (beforeANoun != null) SMALL.put(beforeANoun, value);
        FROM.put(from, plain);
    }

    private static final Pattern WORD = Pattern.compile("\\p{L}+");
    // With their case endings only: "нэгж" also opens "нэгжлэг" (a search of
    // premises), and "сар" opens "сарлаг" and "сарнай".
    private static final Pattern FINE_UNIT = Pattern.compile("нэгж(ийн|ийг|тэй|ээр|ээс|ид)?");
    private static final Pattern MONTH = Pattern.compile("сар(ын|аас|аар|ыг|тай|д)?");

    /** A word, lower case, whether only white space parts it from the word before, and where it is. */
    private record Word(String text, boolean follows, int start, int end) {}

    /** An amount in digits: "12 500 төгрөг" (Даатгалын тухай хууль 10). Not "3.1.төгрөгийн". */
    private static final Pattern DIGIT_AMOUNT = Pattern.compile(
            "(?<![\\p{L}\\d.,])\\d(?:[\\d\\u00a0 ]*\\d)?(?:[.,]\\d+)?(?=\\s*(?:төгрөг|нэгж))",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** What stands in an amount's place in {@link #withoutAmounts}. */
    static final String HIDDEN = "…";

    /**
     * {@code text} with the number of every amount, in words or in digits,
     * replaced by {@link #HIDDEN}, the unit left: "хүнийг … нэгжтэй тэнцэх
     * хэмжээний төгрөгөөр торгоно", "… нэгжээс … нэгжтэй". The law text as
     * the model is shown it (LawTools): the fines are calculatePenalty's to
     * give, and a figure the model reads out of a provision is refused
     * (README item 49). Durations are left.
     */
    public static String withoutAmounts(String text) {
        if (text == null || text.isEmpty()) return text;
        List<Word> words = words(text);
        StringBuilder out = new StringBuilder(text.length());
        int from = 0;
        for (int i = 0; i < words.size(); i++) {
            Kind kind = unit(words.get(i).text());
            if (kind != Kind.UNITS && kind != Kind.MONEY) continue;
            int start = runStart(words, i);
            if (start == i) continue;
            // "нэг зуугаас хоёр зуун нэгжтэй": the lower end with it.
            if (joined(words, start) && FROM.containsKey(words.get(start - 1).text())) {
                start = runStart(words, start - 1);
            }
            out.append(text, from, words.get(start).start()).append(HIDDEN);
            from = words.get(i - 1).end();
        }
        out.append(text, from, text.length());
        return DIGIT_AMOUNT.matcher(out).replaceAll(HIDDEN);
    }

    /** Every figure in {@code text} that is written in words before a unit. */
    static List<Figure> figures(String text) {
        List<Word> words = words(text);
        List<Figure> out = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            Kind kind = unit(words.get(i).text());
            if (kind == null) continue;

            // "ажлын таван өдөр" and "таван ажлын өдөр" both count five.
            int end = i;
            if (kind == Kind.DURATION && joined(words, end) && words.get(end - 1).text().equals("ажлын")) end--;
            int start = runStart(words, end);
            if (start == end) continue;
            // "2026 оны арван нэгэн сарын" is a date.
            if (kind == Kind.DURATION && start > 0 && words.get(start - 1).text().equals("оны")) continue;

            List<String> run = texts(words, start, end);
            String counted = kind == Kind.DURATION ? durationUnit(words.get(i).text()) : null;
            // "хоёр долоо хоног" is two weeks; "арван долоо хоног" is seventeen days.
            if (kind == Kind.DURATION && words.get(i).text().startsWith("хоног") && run.size() > 1
                    && run.get(run.size() - 1).equals("долоо") && !takesAOne(run.get(run.size() - 2))) {
                run = run.subList(0, run.size() - 1);
                counted = "week";
            }
            out.add(new Figure(kind, value(run), phrase(words, start, i), counted));

            // "долоогоос гуч хоног": the lower end is a figure too.
            if (joined(words, start) && FROM.containsKey(words.get(start - 1).text())) {
                int from = runStart(words, start - 1);
                List<String> lower = new ArrayList<>(texts(words, from, start - 1));
                lower.add(FROM.get(words.get(start - 1).text()));
                out.add(new Figure(kind, value(lower), phrase(words, from, i), counted));
            }
        }
        return out;
    }

    /**
     * The number a run of number-words spells: "арван таван" 15, "нэг мянга
     * таван зуун" 1500, "дөрвөн зуун мянган" 400 000.
     */
    static long value(List<String> run) {
        long total = 0;
        long current = 0;
        for (String w : run) {
            Integer small = SMALL.get(w);
            if (small != null) {
                current += small;
            } else if (HUNDRED.contains(w)) {
                current = Math.max(current, 1) * 100;
            } else {
                total += Math.max(current, 1) * BIG.get(w);
                current = 0;
            }
        }
        return total + current;
    }

    private static Kind unit(String w) {
        if (FINE_UNIT.matcher(w).matches()) return Kind.UNITS;
        if (w.startsWith("төгрөг")) return Kind.MONEY;
        if (w.startsWith("хоног") || w.startsWith("өдөр") || w.startsWith("өдр")
                || w.startsWith("жил") || MONTH.matcher(w).matches()) {
            return Kind.DURATION;
        }
        return null;
    }

    /** What a word of time counts, its case ending aside: "өдрийн" days, "сараас" months. */
    static String durationUnit(String w) {
        String lower = w.toLowerCase(Locale.ROOT);
        if (lower.startsWith("жил")) return "year";
        if (lower.startsWith("сар")) return "month";
        return "day";
    }

    /** True for a word a following "долоо" adds to: "арван долоо" is 17, "зуун долоо" 107. */
    private static boolean takesAOne(String w) {
        return TENS.contains(w) || HUNDRED.contains(w) || BIG.containsKey(w);
    }

    private static boolean isNumber(String w) {
        return SMALL.containsKey(w) || HUNDRED.contains(w) || BIG.containsKey(w);
    }

    /** A number-word, the lower end of a range ("долоогоос") among them, in any letter case. */
    static boolean isNumberWord(String w) {
        String lower = w.toLowerCase(Locale.ROOT);
        return isNumber(lower) || FROM.containsKey(lower);
    }

    /** True when the word at {@code i} directly follows the one before it. */
    private static boolean joined(List<Word> words, int i) {
        return i > 0 && words.get(i).follows();
    }

    /** Where the number-words that end just before {@code end} begin. */
    private static int runStart(List<Word> words, int end) {
        int start = end;
        while (joined(words, start) && isNumber(words.get(start - 1).text())) start--;
        return start;
    }

    private static List<Word> words(String text) {
        List<Word> out = new ArrayList<>();
        Matcher m = WORD.matcher(text);
        int previousEnd = 0;
        while (m.find()) {
            out.add(new Word(m.group().toLowerCase(Locale.ROOT), text.substring(previousEnd, m.start()).isBlank(),
                    m.start(), m.end()));
            previousEnd = m.end();
        }
        return out;
    }

    private static List<String> texts(List<Word> words, int from, int to) {
        return words.subList(from, to).stream().map(Word::text).toList();
    }

    private static String phrase(List<Word> words, int from, int toInclusive) {
        return String.join(" ", texts(words, from, toInclusive + 1));
    }
}
