package mn.police.assistant.retrieval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mongolian typed in Latin letters, the way it is typed on a phone without a
 * Cyrillic keyboard ("joloonii unemlehtei hun"), read back into Cyrillic for
 * the search. The law is in Cyrillic, and the embedding model does not match
 * the two scripts: asked which vehicles a B licence covers, the question in
 * Latin letters found the definitions in Дүрэм 1.2, the same question in
 * Cyrillic found 2.1, which answers it (2026-12-24).
 *
 * <p>There is no one way to type it. One Latin letter stands for several
 * Cyrillic ones: "u" for у, ү and sometimes ө, "o" for о and ө, "ii" for ы
 * and ий, "y" for я, ы and й, "v" for в and ү. So each word is spelled every
 * way the letters allow, with the two vowel classes of Mongolian kept apart
 * (a word has а/о/у or э/ө/ү, not both), and the spelling that is a word of
 * the law, or begins like one for longest, is kept: "hun" is хүн and not хун,
 * because only хүн is in the law. A word the law does not have gets the
 * likeliest spelling, the first one tried.
 */
@Component
public class LatinMongolian {

    private static final Logger log = LoggerFactory.getLogger(LatinMongolian.class);

    /** Spellings tried for one word; past this, only the likeliest. */
    static final int MAX_SPELLINGS = 512;

    private static final Pattern LATIN_WORD = Pattern.compile("[A-Za-zÖÜöü]+'?");
    /**
     * Words of a question the law never uses, read as they are meant: the law
     * asks nothing, and "ve" would otherwise be read as үе (a period of time),
     * which is a word of the law, and the question searched as one about time.
     */
    private static final java.util.Map<String, String> QUESTION_WORDS = java.util.Map.of(
            "ve", "вэ", "be", "бэ", "yu", "юу", "yuu", "юу",
            "yah", "яах", "yaj", "яаж", "yamar", "ямар", "ymar", "ямар");
    private static final Set<String> DIGRAPHS =
            Set.of("sh", "ch", "ts", "kh", "zh", "ya", "yo", "yu", "ye", "ii", "vv");

    private final ChunkRepository chunks;
    private volatile Vocabulary vocabulary;

    public LatinMongolian(ChunkRepository chunks) { this.chunks = chunks; }

    /** More Latin letters than Cyrillic ones, and at least three. */
    public static boolean isLatin(String text) {
        if (text == null) return false;
        int latin = 0, cyrillic = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || "öüÖÜ".indexOf(c) >= 0) latin++;
            else if (c >= '\u0400' && c <= '\u04FF') cyrillic++;
        }
        return latin >= 3 && latin > cyrillic;
    }

    /**
     * The text with each word in Latin letters spelled in Cyrillic, when the
     * text is mostly Latin ({@link #isLatin}); otherwise the text as given.
     * Everything else in it (numbers, signs, Cyrillic words) is kept as it is.
     *
     * <p>A word typed with a capital keeps it, and the text starts with one,
     * as written text does: the embedding model tells "Торгуулийг" from
     * "торгуулийг", and a question that started without its capital found
     * other provisions than the same question with it (2026-12-24).
     */
    public String toCyrillic(String text) {
        if (!isLatin(text)) return text;
        Vocabulary words = vocabulary();
        Matcher m = LATIN_WORD.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String typed = m.group();
            String read = word(typed.toLowerCase(Locale.ROOT), words);
            if (Character.isUpperCase(typed.charAt(0))) read = capital(read);
            m.appendReplacement(out, Matcher.quoteReplacement(read));
        }
        m.appendTail(out);
        for (int i = 0; i < out.length(); i++) {
            if (Character.isLetter(out.charAt(i))) {
                out.setCharAt(i, Character.toUpperCase(out.charAt(i)));
                break;
            }
        }
        return out.toString();
    }

    /**
     * A question as it is searched, and as it is matched against the
     * reviewed answers (FaqService): in Cyrillic ({@link #toCyrillic}) and
     * starting with a capital ({@link #capitalized}).
     */
    public String asSearched(String question) {
        return capitalized(toCyrillic(question));
    }

    /**
     * The text starting with a capital, as written text does. The embedding
     * model tells "торгуулийг" from "Торгуулийг": twelve questions typed in
     * lower case found 45 of the 60 provisions the same questions found with
     * their capital, and another first one for two of them (2026-12-24).
     */
    public static String capitalized(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isLetter(c)) {
                return Character.isUpperCase(c) ? text
                        : text.substring(0, i) + Character.toUpperCase(c) + text.substring(i + 1);
            }
        }
        return text;
    }

    private static String capital(String word) {
        return word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    /** The words of the law, read once; none when they cannot be read, and then each word's likeliest spelling. */
    private Vocabulary vocabulary() {
        Vocabulary v = vocabulary;
        if (v != null) return v;
        synchronized (this) {
            if (vocabulary == null) {
                try {
                    vocabulary = new Vocabulary(chunks.words().stream()
                            .map(w -> w.toLowerCase(Locale.ROOT)).toList());
                } catch (RuntimeException e) {
                    // Not kept: the next question tries again.
                    log.warn("the law's words could not be read: {}", e.getClass().getSimpleName());
                    return new Vocabulary(List.of());
                }
            }
            return vocabulary;
        }
    }

    /** One Latin word, lower case, in Cyrillic: the spelling the law knows best, else the likeliest. */
    static String word(String latin, Vocabulary words) {
        String asked = QUESTION_WORDS.get(latin);
        if (asked != null) return asked;
        List<String> spellings = spellings(latin);
        String best = spellings.get(0);
        int bestScore = words.score(best);
        for (String s : spellings) {
            int score = words.score(s);
            if (score > bestScore) {
                best = s;
                bestScore = score;
            }
        }
        return best;
    }

    /** Every Cyrillic spelling of one lower-case Latin word, the likeliest first. */
    static List<String> spellings(String latin) {
        List<String> units = units(latin);
        // The likelier vowel class first: а makes a word back-voweled; э, ө,
        // ү, or a "v" that can only be ү, front-voweled; neither, back first.
        boolean back = latin.indexOf('a') >= 0;
        boolean front = !back && frontCue(units);
        Set<String> out = new LinkedHashSet<>();
        for (boolean frontPass : front ? new boolean[] {true, false} : new boolean[] {false, true}) {
            List<List<String>> options = new ArrayList<>();
            long count = 1;
            for (int i = 0; i < units.size(); i++) {
                List<String> o = options(units, i, frontPass);
                options.add(o);
                count *= o.size();
            }
            if (count > MAX_SPELLINGS) {
                options = options.stream().map(o -> List.of(o.get(0))).toList();
            }
            expand(options, 0, new StringBuilder(), out);
        }
        // The negative ending is -гүй in every word, whatever its vowels.
        List<String> spelled = new ArrayList<>();
        for (String s : out) spelled.add(s.endsWith("гуй") ? s.substring(0, s.length() - 3) + "гүй" : s);
        return List.copyOf(new LinkedHashSet<>(spelled));
    }

    private static void expand(List<List<String>> options, int i, StringBuilder prefix, Set<String> out) {
        if (i == options.size()) {
            out.add(prefix.toString());
            return;
        }
        int length = prefix.length();
        for (String o : options.get(i)) {
            prefix.append(o);
            expand(options, i + 1, prefix, out);
            prefix.setLength(length);
        }
    }

    /** The word cut into the letters and letter pairs that each stand for one sound. */
    static List<String> units(String latin) {
        List<String> units = new ArrayList<>();
        for (int i = 0; i < latin.length(); ) {
            if (i + 1 < latin.length() && DIGRAPHS.contains(latin.substring(i, i + 2))) {
                units.add(latin.substring(i, i + 2));
                i += 2;
            } else {
                units.add(latin.substring(i, i + 1));
                i++;
            }
        }
        return units;
    }

    private static boolean vowel(String unit) {
        return unit != null && ("aeiouyöüq".indexOf(unit.charAt(0)) >= 0 || unit.equals("vv"));
    }

    private static boolean frontCue(List<String> units) {
        for (int i = 0; i < units.size(); i++) {
            String u = units.get(i);
            if (u.equals("e") || u.equals("q") || u.equals("ö") || u.equals("ü") || u.equals("vv")) return true;
            // A "v" with no vowel beside it is ү: "hvn", "vnemleh".
            if (u.equals("v") && !vowel(i > 0 ? units.get(i - 1) : null)
                    && !vowel(i + 1 < units.size() ? units.get(i + 1) : null)) return true;
        }
        return false;
    }

    /** What unit {@code i} may be in Cyrillic, the likeliest first. */
    private static List<String> options(List<String> units, int i, boolean front) {
        String u = units.get(i);
        String prev = i > 0 ? units.get(i - 1) : null;
        String next = i + 1 < units.size() ? units.get(i + 1) : null;
        return switch (u) {
            case "a" -> List.of("а");
            case "e" -> List.of("э", "е");
            case "o" -> List.of(front ? "ө" : "о");
            // "tugrug" is often typed for төгрөг.
            case "u" -> front ? List.of("ү", "ө") : List.of("у");
            case "q", "ö" -> List.of("ө");
            case "ü" -> List.of("ү");
            case "i" -> vowel(prev) && !vowel(next) ? List.of("й", "и")
                    // At the end after a consonant: хууль, торгууль, нь.
                    : next == null && prev != null ? List.of("ь", "и")
                    // Between consonants: ангилал, or ярьж.
                    : prev != null && !vowel(next) ? List.of("и", "ь")
                    : List.of("и");
            case "ii" -> front ? List.of("ий", "ии") : List.of("ы", "ий");
            case "y" -> prev == null ? List.of("я", "ы")
                    : vowel(prev) ? List.of("й", "ы")
                    : List.of("ы", "я", "й");
            case "ya" -> List.of("я");
            case "yo" -> List.of("ё", "йо");
            case "ye" -> List.of("е");
            // "yu" alone is юу, what.
            case "yu" -> next == null ? List.of("юу", "ю") : List.of("ю");
            case "v" -> !front ? List.of("в")
                    : vowel(prev) || vowel(next) ? List.of("в", "ү") : List.of("ү", "в");
            case "vv" -> List.of("үү");
            case "w" -> List.of("в");
            case "sh" -> List.of("ш");
            case "ch" -> List.of("ч");
            // ц, or т and с where two words' sounds meet: мартсан.
            case "ts" -> List.of("ц", "тс");
            case "kh", "h", "x" -> List.of("х");
            case "zh", "j" -> List.of("ж");
            case "c" -> List.of("ц");
            case "'" -> List.of("ь");
            case "b" -> List.of("б");
            case "d" -> List.of("д");
            case "f" -> List.of("ф");
            case "g" -> List.of("г");
            case "k" -> List.of("к");
            case "l" -> List.of("л");
            case "m" -> List.of("м");
            case "n" -> List.of("н");
            case "p" -> List.of("п");
            case "r" -> List.of("р");
            case "s" -> List.of("с");
            case "t" -> List.of("т");
            case "z" -> List.of("з");
            default -> List.of(u);
        };
    }

    /** The words of the law in force, lower case. */
    static final class Vocabulary {
        private final Set<String> words;
        private final NavigableSet<String> sorted;

        Vocabulary(Collection<String> words) {
            this.words = new HashSet<>(words);
            this.sorted = new TreeSet<>(words);
        }

        /**
         * How well a spelling fits the law: a word of it beats any other
         * spelling; else the length of its longest beginning, from three
         * letters, that some word of the law begins with (the law has
         * "ангилал", the question "ангилалын"); else 0.
         */
        int score(String spelling) {
            if (words.contains(spelling)) return 1000 + spelling.length();
            for (int n = spelling.length() - 1; n >= 3; n--) {
                String start = spelling.substring(0, n);
                String after = sorted.ceiling(start);
                if (after != null && after.startsWith(start)) return n;
            }
            return 0;
        }
    }
}
