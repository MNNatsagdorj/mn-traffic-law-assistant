package mn.police.assistant.retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Provisions that apply only to someone whose licence was taken already, and
 * whether a question says it was.
 *
 * <p>Эрүүгийн хууль 27.10 part 5 is the crime of driving drunk, or refusing
 * the test, by "тээврийн хэрэгсэл жолоодох эрхээ хасуулсан хүн": someone
 * whose licence was taken. Apart from that it reads like Зөрчлийн тухай хууль
 * 14.7 part 5, the ordinary drunk driver's, and the search found it first for
 * 28 of 52 questions about drunk driving. Found first, its fine (from 2,700
 * units) was looked up first (ChatService.FOUND_FINES), and the fine shown is
 * that of the first provision the answer cites (AnswerValidator.penaltyFor):
 * an ordinary drunk driver could be shown the crime's (README item 47).
 *
 * <p>So unless the question says the licence was taken, or that it happened
 * again, such a provision comes after the others found. It is not left out:
 * with five hits asked for it is the fifth, and the model and the reader still
 * see it, for whom it is the law.
 */
final class PriorSanction {

    private PriorSanction() {}

    /** The provision's subject: a person whose licence was taken. The only one in the corpus (2026-12-25). */
    private static final Pattern CONDITIONED = Pattern.compile("эрхээ хасуулсан хүн");

    /**
     * The question says the licence was taken (хасуулсан, хасагдаад,
     * хураалгасан, хасалттай) or that it is again (дахин, давтан). Only the
     * past: "хасуулах уу?" asks what an ordinary drunk driver gets.
     */
    private static final Pattern SAID = Pattern.compile(
            "(?<!\\p{L})(?:(?:хасуул|хасагд|хураалга|хураагд)(?:с|аад|чих(?:с|аад))"
            + "|хасалттай|дахин|дахиад|давтан|хоёр дахь|өмнө нь)");

    /** {@code hits} with those that apply only after a licence was taken last, unless {@code query} says it was. */
    static List<Chunk> last(List<Chunk> hits, String query) {
        if (query != null && SAID.matcher(query.toLowerCase(Locale.ROOT)).find()) return hits;
        List<Chunk> first = new ArrayList<>();
        List<Chunk> conditioned = new ArrayList<>();
        for (Chunk c : hits) (c.text() != null && CONDITIONED.matcher(c.text()).find() ? conditioned : first).add(c);
        if (conditioned.isEmpty()) return hits;
        first.addAll(conditioned);
        return List.copyOf(first);
    }
}
