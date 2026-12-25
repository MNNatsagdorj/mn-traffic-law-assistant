package mn.police.assistant.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One part of an article, as retrieval returns it. The components are read by
 * name from the columns {@link ChunkRepository} selects (chunk_id is chunkId,
 * and so on), so a component added here needs its column in every SELECT there.
 */
public record Chunk(String chunkId, String lawId, String article, String part,
                    String headingPath, String text, Integer lastAmendedYear,
                    double score) {

    Chunk withScore(double s) {
        return new Chunk(chunkId, lawId, article, part, headingPath, text,
                lastAmendedYear, s);
    }

    /**
     * Human-readable citation. Laws are cited as "14.7 дугаар зүйлийн 5
     * дахь хэсэг"; the ordinal (дугаар/дүгээр) follows vowel harmony, so
     * it is taken from heading_path where the ingest step preserved it
     * rather than guessed here. Замын хөдөлгөөний дүрэм is a Government
     * resolution with no зүйл at all — its clauses are cited by number.
     */
    public String citation() {
        return citation(part);
    }

    private static final String NUM = "[0-9]+[⁰¹²³⁴⁵⁶⁷⁸⁹]*";

    /** A part or an item as stored: "5", "12¹", "5.4". */
    private static final Pattern NUMBERED = Pattern.compile(NUM + "(?:\\." + NUM + ")*");

    /**
     * A part or an item as printed at the start of its line: "5.Жолооч:",
     * "12¹.Ажлын", "5.4.Монгол Улсад". The dot after the number ends it.
     */
    private static final Pattern NUMBERED_LINE =
            Pattern.compile("(?m)^(" + NUM + "(?:\\." + NUM + ")*)\\.(?![0-9⁰¹²³⁴⁵⁶⁷⁸⁹])");

    /** The parts and items printed in a text, in order: "1", "2", "3", "3.1", … */
    public static List<String> numbersIn(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = NUMBERED_LINE.matcher(text);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    /**
     * Where each part of a text starts: the numbered lines no deeper than the
     * first one, so that the items of a part (5.1, 5.2) stay in it. In
     * 14.7:p1 the lines "1.", "2.", "4.", "5.", "6."; in a sub-chunk that
     * opens at an item (13.10:p5.4), "5.4.", "5.5." and "6.".
     */
    public static List<Integer> partStarts(String text) {
        List<Integer> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = NUMBERED_LINE.matcher(text);
        int depth = -1;
        while (m.find()) {
            int d = m.group(1).split("\\.").length;
            if (depth < 0) depth = d;
            if (d <= depth) out.add(m.start());
        }
        return out;
    }

    /**
     * The one part a text shows, with or without its items ("5" for "5.Жолооч:
     * 5.1. … 5.3. …"); null when it shows several parts, or none numbered.
     */
    public static String onlyPart(String text) {
        List<String> numbers = numbersIn(text);
        if (numbers.isEmpty()) return null;
        String first = numbers.get(0);
        for (String n : numbers) {
            if (!n.equals(first) && !n.startsWith(first + ".")) return null;
        }
        return first;
    }

    /**
     * The citation of what was shown from this chunk. A sub-chunk of a long
     * article holds several parts (14.7:p1 holds parts 1 to 6; 13.10:p5.4
     * holds items 5.4 to 5.6 and part 6) and is cited from the first number
     * shown to the last: "14.7 дугаар зүйлийн 1–6 дахь хэсэг". Cited by its
     * first alone, it told a model that an offence of part 6 was part 1, and
     * the model asked calculatePenalty for part 1's fine. What is shown may
     * start after the chunk's first part (LawTools.excerpt). A part shown
     * with its items (5, 5.1, 5.3) is that part: "5 дахь хэсэг".
     */
    public String citationOf(String shown) {
        if (part == null || !NUMBERED.matcher(part).matches()) return citation();
        List<String> numbers = numbersIn(shown);
        if (numbers.isEmpty()) return citation(part);
        String first = compare(numbers.get(0), part) > 0 ? numbers.get(0) : part;
        String last = numbers.get(numbers.size() - 1);
        boolean range = compare(last, first) > 0 && !last.startsWith(first + ".");
        return citation(range ? first + "–" + last : first);
    }

    /** Order of two numbers as printed: 5.4 < 6, 12 < 12¹ < 13, 5 < 5.1. */
    static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.min(x.length, y.length); i++) {
            int c = Integer.compare(leading(x[i]), leading(y[i]));
            if (c == 0) c = Integer.compare(x[i].length(), y[i].length());   // 12 → 12¹
            if (c != 0) return c;
        }
        return Integer.compare(x.length, y.length);
    }

    /** "12¹" → 12. */
    private static int leading(String n) {
        int i = 0;
        while (i < n.length() && n.charAt(i) >= '0' && n.charAt(i) <= '9') i++;
        return i == 0 ? -1 : Integer.parseInt(n.substring(0, i));
    }

    private String citation(String parts) {
        String base;
        int z = headingPath == null ? -1 : headingPath.indexOf(" зүйл");
        if (z > 0) {
            base = headingPath.substring(0, z) + " зүйл";      // "14.7 дугаар зүйл"
        } else if ("durem".equals(lawId)) {
            base = "Замын хөдөлгөөний дүрмийн " + article;
        } else {
            base = article + " дугаар зүйл";
        }
        if (parts == null || parts.isBlank() || parts.equals(article)) {
            return base;
        }
        return z > 0 ? base + "ийн " + parts + " дахь хэсэг" : base;
    }
}
