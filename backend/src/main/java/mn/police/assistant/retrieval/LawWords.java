package mn.police.assistant.retrieval;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The law's own words for an offence a question names in everyday words, to
 * search with beside the question ({@link HybridRetriever#search}).
 *
 * <p>People do not write as Зөрчлийн тухай хууль 14.7 part 5 does
 * ("согтуурсан, мансуурсан үедээ тээврийн хэрэгсэл жолоодсон"): they had a
 * beer ("пиво уусны дараа"), drank ("архи уучихаад"), were asked to blow
 * ("үлээлгэх"). Searched as typed, such a question found 14.6 part 6
 * (permitting a drunk driver onto the road) or the criminal code first, and
 * a question about refusing the breath test nothing of 14.7 at all: the law
 * says "шалгуулахаас зайлсхийсэн", which shares no word with it (README item
 * 46). Through a red light ("улаан гэрлээр гарсан") is 14.7 part 23, "гэрлэн,
 * эсхүл зохицуулагчийн дохиог зөрчин", and searched as typed found a car's
 * lights instead (parts 14, 16, 41; item 48).
 *
 * <p>An offence word starts the second search. A context word ("машин",
 * "үнэмлэх") only joins one: searched alone, "тээврийн хэрэгсэл" finds
 * nothing in particular, and most questions have it.
 */
public final class LawWords {

    private LawWords() {}

    private static final Map<Pattern, String> OFFENCES = new LinkedHashMap<>();
    private static final Map<Pattern, String> CONTEXT = new LinkedHashMap<>();

    /** Words that start with one of {@code starts}, lower case. */
    private static Pattern starting(String starts) {
        return Pattern.compile("(?<!\\p{L})(?:" + starts + ")");
    }

    static {
        // Drink: "уусан", "уучихаад", "уугаад", "уух", not the particle "уу".
        // As 14.7 part 5.1 says it, with the driving: "согтуурсан үедээ"
        // alone put Эрүүгийн хууль 16.2 (getting a child to drink) among the
        // first five for 21 of 52 questions on drunk driving.
        String drunkDriving = "Жолооч согтуурсан, мансуурсан үедээ тээврийн хэрэгсэл жолоодсон";
        OFFENCES.put(starting("архи|пиво|шар айраг|уусан|уусны|уугаад|уучих|уух|шартсан|согтуу"), drunkDriving);
        OFFENCES.put(starting("хар тамхи|мансуур"), drunkDriving);
        // The breath test, as 14.7 part 5.3 says refusing it.
        OFFENCES.put(starting("үлээ|амьсгал|алкотест|шалгуулахгүй|шалгуулахаас"),
                "согтуурсан, мансуурсан эсэхийг зохих журмын дагуу шалгуулахаас зайлсхийсэн");
        // 14.7 part 22.
        OFFENCES.put(starting("утас|утсаа|утсаар"), "тээврийн хэрэгсэл жолоодох үед хөдөлгөөнт утас хэрэглэсэн");
        // 14.7 part 23: through a red light ("улаан гэрлээр", "улаанаар
        // гарсан"), or a signal broken. Not the yellow or the green: what
        // they allow is the rules' (Дүрэм 8.9, 8.19), asked more than fined.
        OFFENCES.put(starting("улаан\\s+гэр|улаанаар|улаан\\s+дээр|улаанд(?!\\p{L})"
                        + "|дохио\\p{L}*\\s+зөрч|гэр(?:эл|л)\\p{L}*\\s+зөрч"),
                "Жолооч гэрлэн, эсхүл зохицуулагчийн дохиог зөрчин замын хөдөлгөөнд оролцсон");
        CONTEXT.put(starting("машин"), "тээврийн хэрэгсэл");
        CONTEXT.put(starting("үнэмлэх"), "жолоодох эрх");
    }

    /** The law's words for the offences {@code query} names, joined; null when it names none. */
    public static String of(String query) {
        if (query == null) return null;
        String lower = query.toLowerCase(Locale.ROOT);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        OFFENCES.forEach((p, law) -> { if (p.matcher(lower).find()) out.add(law); });
        if (out.isEmpty()) return null;
        CONTEXT.forEach((p, law) -> {
            if (p.matcher(lower).find() && out.stream().noneMatch(w -> w.contains(law))) out.add(law);
        });
        return String.join(", ", List.copyOf(out));
    }
}
