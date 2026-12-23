package mn.police.assistant.law;

import mn.police.assistant.law.ProvisionRepository.Provision;
import mn.police.assistant.tools.PenaltyRepository;
import mn.police.assistant.tools.PenaltyRepository.Listed;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The two reference pages of the citizen site, put together from the stored
 * law and nothing else: the traffic rules chapter by chapter (Дүрэм), and the
 * fines of the traffic articles of Зөрчлийн тухай хууль part by part
 * (Торгууль).
 *
 * <p>Every text is the law's own, as the loader stored it; nothing is
 * summarised or reworded. Every amount is a parsed penalty row times the
 * statutory unit, the same figures the chat's tools use, and app.review.gate
 * holds them back here as it does there.
 */
@Service
public class LawBooks {

    /** The traffic rules: chapters in the rules' order, each with its clauses. */
    public record RuleBook(String lawId, List<Chapter> chapters) {}

    /** One chapter, "Арван хоёр. Тээврийн хэрэгслийн хурд", and its clauses. */
    public record Chapter(String heading, List<Clause> clauses) {}

    /** One clause, "12.1", and its whole text with its items. */
    public record Clause(String article, String text) {}

    /**
     * The fines. {@code gated}: only amounts an official signed off are in
     * the list, so a part may have none yet. {@code mntPerUnit} is the
     * statutory unit the amounts were worked out with.
     */
    public record FineBook(long mntPerUnit, boolean gated, List<FineArticle> articles) {}

    /** One article, its heading as the law writes it ("14.7 дугаар зүйл. ..."), and its parts. */
    public record FineArticle(String lawId, String article, String title, List<FinePart> parts) {}

    /**
     * One part (хэсэг) of an article: its number, its text with its items,
     * and the sanctions stated in it. {@code text} is null only for a
     * sanction whose part could not be found in the stored text.
     */
    public record FinePart(String part, String text, List<Sanction> sanctions) {}

    /**
     * One sanction. {@code part} is where it is stated, the part or one of
     * its items ("3.2"); {@code subject} is whom it applies to, a
     * penalty_subject value; {@code mnt} is {@code units} times the unit.
     */
    public record Sanction(String part, String subject, int units, long mnt, boolean licenceDeprived,
                           Integer licenceMonthsMin, Integer licenceMonthsMax,
                           Integer detentionDaysMin, Integer detentionDaysMax,
                           boolean confiscation, boolean verified) {}

    private final ProvisionRepository provisions;
    private final PenaltyRepository penalties;
    private final boolean gate;
    private final String rulesLaw;
    private final List<String> fineArticles;

    public LawBooks(ProvisionRepository provisions, PenaltyRepository penalties,
                    @Value("${app.review.gate:true}") boolean gate,
                    @Value("${app.rules.law:durem}") String rulesLaw,
                    @Value("${app.fines.articles:zorchil:14.7}") List<String> fineArticles) {
        this.provisions = provisions;
        this.penalties = penalties;
        this.gate = gate;
        this.rulesLaw = rulesLaw;
        this.fineArticles = List.copyOf(fineArticles);
    }

    public RuleBook rules() {
        return rules(rulesLaw, provisions.inForce(rulesLaw));
    }

    public FineBook fines() {
        long perUnit = penalties.mntPerUnit();
        List<FineArticle> articles = new ArrayList<>();
        for (String entry : fineArticles) {
            String[] key = entry.strip().split(":", 2);
            if (key.length != 2) throw new IllegalStateException("app.fines.articles: not law:article: " + entry);
            List<Provision> chunks = provisions.inForce(key[0], key[1]);
            List<Listed> rows = penalties.listed(key[0], key[1], gate);
            if (chunks.isEmpty() && rows.isEmpty()) continue;
            articles.add(new FineArticle(key[0], key[1], title(chunks), parts(chunks, rows, perUnit)));
        }
        return new FineBook(perUnit, gate, articles);
    }

    // ---- assembly, pure so it can be tested without a database

    /**
     * "1.2" before "1.10" before "2.1"; a part's items after the part. A
     * segment that is not a number sorts after the numbers, by its text;
     * the empty string, no part at all, comes first.
     */
    static final Comparator<String> NUMBERED = (a, b) -> {
        if (a.equals(b)) return 0;
        if (a.isEmpty()) return -1;
        if (b.isEmpty()) return 1;
        String[] x = a.split("\\.", -1);
        String[] y = b.split("\\.", -1);
        for (int i = 0; i < Math.min(x.length, y.length); i++) {
            int c = segment(x[i], y[i]);
            if (c != 0) return c;
        }
        return Integer.compare(x.length, y.length);
    };

    private static final Pattern DIGITS = Pattern.compile("\\d+");

    private static int segment(String a, String b) {
        boolean na = DIGITS.matcher(a).matches();
        boolean nb = DIGITS.matcher(b).matches();
        if (na && nb) {
            String x = a.replaceFirst("^0+(?=.)", "");
            String y = b.replaceFirst("^0+(?=.)", "");
            return x.length() != y.length() ? Integer.compare(x.length(), y.length()) : x.compareTo(y);
        }
        if (na != nb) return na ? -1 : 1;
        return a.compareTo(b);
    }

    /** Where a chunk starts within its article, for putting an article's chunks back in order. */
    private static String start(Provision p) {
        return p.part() == null ? "" : p.part();
    }

    /**
     * The chunk's text without the heading line the loader repeats at the top
     * of every sub-chunk ("Гурав. Жолоочийн үүрэг > 3.4", "14.7 дугаар зүйл.
     * ..."). A chunk whose first line is anything else keeps it.
     */
    static String body(Provision p) {
        String text = p.text().strip();
        String heading = p.headingPath() == null ? "" : p.headingPath().strip();
        int nl = text.indexOf('\n');
        String first = nl < 0 ? text : text.substring(0, nl);
        if (!heading.isEmpty() && first.strip().equals(heading)) {
            return nl < 0 ? "" : text.substring(nl + 1).strip();
        }
        return text;
    }

    static RuleBook rules(String lawId, List<Provision> chunks) {
        Map<String, List<Provision>> byArticle = new TreeMap<>(NUMBERED);
        for (Provision p : chunks) byArticle.computeIfAbsent(p.article(), a -> new ArrayList<>()).add(p);

        Map<String, List<Clause>> chapters = new LinkedHashMap<>();
        for (Map.Entry<String, List<Provision>> e : byArticle.entrySet()) {
            List<Provision> pieces = e.getValue();
            pieces.sort(Comparator.comparing(LawBooks::start, NUMBERED));
            String text = pieces.stream().map(LawBooks::body).filter(s -> !s.isEmpty())
                    .collect(Collectors.joining("\n"));
            String heading = pieces.get(0).heading() == null ? "" : pieces.get(0).heading().strip();
            chapters.computeIfAbsent(heading, h -> new ArrayList<>()).add(new Clause(e.getKey(), text));
        }
        return new RuleBook(lawId, chapters.entrySet().stream()
                .map(c -> new Chapter(c.getKey(), List.copyOf(c.getValue()))).toList());
    }

    /** The article's heading line as the law writes it, or null when nothing of it is stored. */
    static String title(List<Provision> chunks) {
        return chunks.stream().map(Provision::headingPath).filter(h -> h != null && !h.isBlank())
                .map(String::strip).findFirst().orElse(null);
    }

    /**
     * A line that starts a part: "7.Тээврийн ..." and not an item, "3.1.согтууруулах
     * ...". The stored text also has "5.3ам" for "5.Зам", a letter read as a
     * digit, which is part 5.
     */
    private static final Pattern PART_LINE = Pattern.compile("^(\\d{1,3})\\.(?!\\d+\\.)");

    /** One part's number and text, as found in the stored text. */
    record PartText(String number, String text) {}

    /**
     * The article's parts. A part runs from its own line to the next part's;
     * a part number counts only when it is higher than the last one, so a
     * line that happens to start with a smaller number stays in its part.
     * Text before the first part (there is none in the traffic articles) is
     * a part with no number.
     */
    static List<PartText> partTexts(List<Provision> chunks) {
        List<Provision> ordered = new ArrayList<>(chunks);
        ordered.sort(Comparator.comparing(LawBooks::start, NUMBERED));
        List<PartText> parts = new ArrayList<>();
        String number = null;
        int last = 0;
        StringBuilder text = null;
        for (Provision p : ordered) {
            for (String line : body(p).split("\n")) {
                if (line.isBlank()) continue;
                Matcher m = PART_LINE.matcher(line);
                if (m.find()) {
                    int n = Integer.parseInt(m.group(1));
                    if (n > last) {
                        if (text != null) parts.add(new PartText(number, text.toString()));
                        number = String.valueOf(n);
                        last = n;
                        text = new StringBuilder(line.strip());
                        continue;
                    }
                }
                if (text == null) text = new StringBuilder(line.strip());
                else text.append('\n').append(line.strip());
            }
        }
        if (text != null) parts.add(new PartText(number, text.toString()));
        return parts;
    }

    private static final List<String> SUBJECTS = List.of("individual", "legal_entity", "permit_holder", "unknown");

    private static int subjectOrder(String subject) {
        int i = SUBJECTS.indexOf(subject);
        return i < 0 ? SUBJECTS.size() : i;
    }

    /** The part a sanction belongs to: the first number of where it is stated; "" for none. */
    private static String topPart(String part) {
        if (part == null || part.isBlank()) return "";
        return part.strip().split("\\.", 2)[0];
    }

    static List<FinePart> parts(List<Provision> chunks, List<Listed> rows, long perUnit) {
        Comparator<Listed> order = Comparator
                .comparing((Listed r) -> r.part() == null ? "" : r.part(), NUMBERED)
                .thenComparingInt(r -> subjectOrder(r.subject()));
        Map<String, List<Sanction>> byPart = new LinkedHashMap<>();
        rows.stream().sorted(order).forEach(r -> byPart
                .computeIfAbsent(topPart(r.part()), k -> new ArrayList<>())
                .add(sanction(r, perUnit)));

        List<FinePart> parts = new ArrayList<>();
        for (PartText t : partTexts(chunks)) {
            List<Sanction> s = byPart.remove(t.number() == null ? "" : t.number());
            parts.add(new FinePart(t.number(), t.text(), s == null ? List.of() : List.copyOf(s)));
        }
        // A sanction whose part is not in the stored text is still listed, without text.
        byPart.forEach((k, s) -> parts.add(new FinePart(k.isEmpty() ? null : k, null, List.copyOf(s))));
        parts.sort(Comparator.comparing((FinePart p) -> p.part() == null ? "" : p.part(), NUMBERED));
        return List.copyOf(parts);
    }

    private static Sanction sanction(Listed r, long perUnit) {
        return new Sanction(r.part(), r.subject(), r.units(), Math.multiplyExact(r.units(), perUnit),
                r.licenceDeprived(), r.licenceMin(), r.licenceMax(), r.detentionMin(), r.detentionMax(),
                r.confiscation(), r.verified());
    }
}
