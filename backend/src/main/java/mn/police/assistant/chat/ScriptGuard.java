package mn.police.assistant.chat;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether a piece of the answer is written in Mongolian.
 *
 * <p>A model prompted in Mongolian still drifts mid-answer into Russian,
 * English or Chinese, which a reader who asked in Mongolian may not be able
 * to read at all, or may read wrongly. The prompt makes that rarer
 * (ChatService); this catches what gets through, and the answer is refused.
 *
 * <p>What gives a drift away, field by field:
 * <ul>
 *   <li>a letter of any script but Cyrillic and Latin (Chinese, Japanese,
 *       Korean, the traditional Mongolian script);</li>
 *   <li>four Latin words in a row, or Latin as more than half the letters:
 *       an English sentence, or Mongolian typed in Latin letters. A name, an
 *       abbreviation or an address ("Toyota Prius", "SMS", "legalinfo.mn",
 *       a link) is fine;</li>
 *   <li>Russian, which is Cyrillic too: two of its common words ("не",
 *       "что", "для", ...), none of which is a Mongolian word; one of them in
 *       40 Cyrillic letters without ө or ү; or 200 Cyrillic letters without
 *       ө or ү, which every Mongolian sentence that long in the corpus
 *       has.</li>
 * </ul>
 *
 * <p>The reason it returns names the rule, never the text: the answer
 * restates the question, and the reason is logged.
 */
public final class ScriptGuard {

    private ScriptGuard() {}

    /**
     * Not one of them is a Mongolian word: measured on the whole corpus
     * (2,100 chunks, 0 occurrences). Single letters are left out, because
     * Mongolian numbers list items with them ("а)", "в)").
     */
    private static final Set<String> RUSSIAN = Set.of(
            "не", "на", "что", "это", "для", "по", "со", "от", "из", "как", "или", "но", "же", "бы",
            "при", "если", "который", "которая", "которые", "также", "является", "может", "должен",
            "будет", "только", "вы", "мы", "она", "они", "его", "ее", "её", "ли", "чтобы", "течение",
            "после", "до", "можете", "можно", "нужно", "необходимо", "следует", "вам", "вас", "ваш",
            "ваше", "вашего", "все", "всех", "был", "была", "были", "есть", "уже", "еще", "ещё", "где",
            "когда", "чем", "без", "под", "между", "через", "штраф", "штрафа", "размере", "рабочих", "дней");

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}]+");
    /** Links, e-mail addresses and domain names: Latin, and none of them a drift. */
    private static final Pattern ADDRESS = Pattern.compile(
            "(?i)(?:https?://|www\\.)\\S+|[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+|\\b[\\w-]+(?:\\.[\\w-]+)*\\.(?:mn|com|org|net|gov|info)\\b\\S*");
    static final int LATIN_RUN = 4;
    static final double LATIN_SHARE = 0.5;
    static final int RUSSIAN_WORDS = 2;
    static final int WITH_A_RUSSIAN_WORD = 40;
    static final int WITHOUT_OU = 200;

    public static boolean isMongolian(String text) {
        return problem(text) == null;
    }

    /** Null when {@code text} reads as Mongolian; otherwise which rule it broke. */
    public static String problem(String text) {
        if (text == null || text.isBlank()) return null;
        text = ADDRESS.matcher(text).replaceAll(" ");
        int cyrillic = 0, latin = 0, mongolianOnly = 0;
        for (int i = 0; i < text.length(); ) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (!Character.isLetter(c)) continue;
            Character.UnicodeScript script = Character.UnicodeScript.of(c);
            if (script == Character.UnicodeScript.CYRILLIC) {
                cyrillic++;
                if ("ӨөҮү".indexOf(c) >= 0) mongolianOnly++;
            } else if (script == Character.UnicodeScript.LATIN) {
                latin++;
            } else {
                return "letters of the " + script.name().toLowerCase(Locale.ROOT) + " script";
            }
        }
        int letters = cyrillic + latin;
        if (letters >= 40 && latin > LATIN_SHARE * letters) return "mostly Latin letters";

        int run = 0, russian = 0;
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            String w = m.group();
            if (isLatin(w)) {
                if (++run >= LATIN_RUN) return LATIN_RUN + " Latin words in a row";
            } else {
                run = 0;
                if (RUSSIAN.contains(w.toLowerCase(Locale.ROOT)) && ++russian >= RUSSIAN_WORDS) {
                    return "Russian words";
                }
            }
        }
        if (russian > 0 && cyrillic >= WITH_A_RUSSIAN_WORD && mongolianOnly == 0) return "Russian words";
        if (cyrillic >= WITHOUT_OU && mongolianOnly == 0) return "Cyrillic without ө or ү";
        return null;
    }

    private static boolean isLatin(String word) {
        int c = word.codePointAt(0);
        return Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN;
    }
}
