package mn.police.assistant.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Provisions for a particular case, and whether a question names it: found
 * for a question that does not, such a provision comes after the others
 * found. It is not left out: with five hits asked for it is among them, and
 * the model and the reader still see it, for whom it is the law.
 *
 * <p>The first hit that sets a fine gets it looked up (ChatService
 * .FOUND_FINES), and the fine shown is that of the first provision the
 * answer cites (AnswerValidator.penaltyFor), which the 4B cites in the order
 * found. So the case's fine was shown for the ordinary one:
 * <ul>
 *   <li>Эрүүгийн хууль 27.10 part 5, driving drunk by "тээврийн хэрэгсэл
 *       жолоодох эрхээ хасуулсан хүн", someone whose licence was taken:
 *       apart from that it reads like Зөрчлийн тухай хууль 14.7 part 5, and
 *       was found first for 28 of 52 questions about drunk driving, its fine
 *       from 2,700 units (README item 47);</li>
 *   <li>Зөрчлийн тухай хууль 14.7 parts 16 and 17, a vehicle fitted with
 *       forbidden sirens and lights, and not giving way to one using them:
 *       "гэрлэн дохио" is in both, and asked what a red light costs, part
 *       16's 100 units were shown, not part 23's 20 (item 48).</li>
 * </ul>
 */
final class ParticularCase {

    private ParticularCase() {}

    /** A provision's subject, as its text says it, and what a question says that names the case. */
    private record Case(Pattern provision, Pattern named) {}

    private static Pattern starting(String starts) {
        return Pattern.compile("(?<!\\p{L})(?:" + starts + ")");
    }

    private static final List<Case> CASES = List.of(
            // The only chunk with it (2026-12-25). Named: the licence taken,
            // only in the past ("хасуулах уу?" asks what an ordinary drunk
            // driver gets), or again.
            new Case(Pattern.compile("эрхээ хасуулсан хүн"),
                    starting("(?:хасуул|хасагд|хураалга|хураагд)(?:с|аад|чих(?:с|аад))"
                            + "|хасалттай|дахин|дахиад|давтан|хоёр дахь|өмнө нь")),
            // 14.7 parts 16 and 17, and no other chunk (2026-12-25).
            new Case(Pattern.compile("дохио суурилуулсан|дохио ажиллуулсан тээврийн хэрэгслийн жолоочид"),
                    starting("тусгай|дуут|сирен|сирэн|анивчуур|мигалк|суурилуул|онцгой|түргэн тусламж"
                            + "|гал унтраа|цагдаагийн машин|давуу эрх")));

    /** {@code hits} with those of a case {@code query} does not name last, each in the order found. */
    static List<Chunk> last(List<Chunk> hits, String query) {
        String asked = query == null ? "" : query.toLowerCase(Locale.ROOT);
        List<Case> unnamed = CASES.stream().filter(c -> !c.named().matcher(asked).find()).toList();
        if (unnamed.isEmpty()) return hits;
        List<Chunk> first = new ArrayList<>();
        List<Chunk> particular = new ArrayList<>();
        for (Chunk c : hits) {
            boolean ofACase = c.text() != null && unnamed.stream().anyMatch(k -> k.provision().matcher(c.text()).find());
            (ofACase ? particular : first).add(c);
        }
        if (particular.isEmpty()) return hits;
        first.addAll(particular);
        return List.copyOf(first);
    }
}
