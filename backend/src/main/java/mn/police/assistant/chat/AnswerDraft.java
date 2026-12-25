package mn.police.assistant.chat;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the model has written of the answer so far, as the page may show it
 * while the model writes (ChatService.answer, the "draft" event): its
 * summary, its steps and its options, the prose of it. The answer that is
 * served is still the one the validator passes, in place of this.
 *
 * <p>No figure is shown that the tools did not return. A number and the two
 * words after it are held back until those words are written: the unit
 * decides what a number is ("400 нэгж" is the fine, "400 төгрөг" is not).
 * Then each text shown is checked as the validator checks the answer's
 * (AnswerValidator.Figures, ScriptGuard). When one fails, nothing more is
 * shown: the answer it is part of will be refused, and the page then shows
 * the refusal in place of the draft. An amount shown and then withdrawn has
 * still been read. What the validator repairs is shown repaired: a count of
 * days as the tools count it ("ажлын 5 өдөр"), and no option's cost that
 * names an amount.
 */
public final class AnswerDraft {

    /** The prose of the answer so far, each text as far as it may be shown: the "draft" event. */
    public record Draft(String situationSummary, List<String> immediateSteps, List<OptionDraft> options) {
        boolean blank() {
            return situationSummary == null && immediateSteps.isEmpty() && options.isEmpty();
        }
    }

    public record OptionDraft(String labelMn, String descriptionMn, String costMn) {}

    private static final Draft EMPTY = new Draft(null, List.of(), List.of());

    /** Words that are not digits nor number-words, after the last figure, before it is shown. */
    static final int WORDS_AFTER_A_FIGURE = 2;

    private static final Pattern WORD = Pattern.compile("\\S+");
    private static final Pattern DIGIT = Pattern.compile("\\d");
    private static final Pattern LETTERS = Pattern.compile("\\p{L}+");

    private final ToolLedger ledger;
    private final StringBuilder raw = new StringBuilder();
    private Draft shown = EMPTY;
    private boolean held;

    AnswerDraft(ToolLedger ledger) {
        this.ledger = ledger;
    }

    void append(String text) {
        if (text != null) raw.append(text);
    }

    /** A new round of the model's: what it wrote before is not the answer, nor what held it. */
    void restart() {
        raw.setLength(0);
        shown = EMPTY;
        held = false;
    }

    /** Everything the model wrote in this round, as it wrote it. */
    String raw() {
        return raw.toString();
    }

    /** True once a text failed its check: nothing more is shown. */
    boolean held() {
        return held;
    }

    /** The draft as it may be shown now, when that differs from what was last; else empty. */
    Optional<Draft> next() {
        if (held) return Optional.empty();
        PartialJson.Result p = PartialJson.parse(raw);
        AnswerValidator.Figures figures = AnswerValidator.Figures.of(ledger);
        JsonNode root = p.root();

        String summary = shown(root.get("situationSummary"), "/situationSummary", p.open(), figures, false);
        if (held) return Optional.empty();
        List<String> steps = new ArrayList<>();
        JsonNode stepNodes = root.get("immediateSteps");
        if (stepNodes != null && stepNodes.isArray()) {
            for (int i = 0; i < stepNodes.size(); i++) {
                String step = shown(stepNodes.get(i), "/immediateSteps/" + i, p.open(), figures, false);
                if (held) return Optional.empty();
                if (step != null) steps.add(step);
            }
        }
        List<OptionDraft> options = new ArrayList<>();
        JsonNode optionNodes = root.get("options");
        if (optionNodes != null && optionNodes.isArray()) {
            for (int i = 0; i < optionNodes.size(); i++) {
                JsonNode o = optionNodes.get(i);
                if (o == null || !o.isObject()) continue;
                String at = "/options/" + i + "/";
                String label = shown(o.get("labelMn"), at + "labelMn", p.open(), figures, false);
                String description = shown(o.get("descriptionMn"), at + "descriptionMn", p.open(), figures, false);
                String cost = shown(o.get("costMn"), at + "costMn", p.open(), figures, true);
                if (held) return Optional.empty();
                if (label != null || description != null || cost != null) {
                    options.add(new OptionDraft(label, description, cost));
                }
            }
        }
        Draft now = new Draft(summary, List.copyOf(steps), List.copyOf(options));
        if (now.equals(shown) || now.blank()) return Optional.empty();
        shown = now;
        return Optional.of(now);
    }

    /**
     * The prose the model has finished writing, as an answer of nothing else:
     * the summary and the steps it has closed, and the options it has gone
     * past (a later option or a field after the options has begun). Nothing
     * it writes next changes these, so a check they fail, after the repairs
     * the answer gets, the answer fails too (ChatService.refusedAlready).
     */
    AnswerContract settled() {
        PartialJson.Result p = PartialJson.parse(raw);
        JsonNode root = p.root();
        String summary = closed(root.get("situationSummary"), "/situationSummary", p.open());
        List<String> steps = new ArrayList<>();
        JsonNode stepNodes = root.get("immediateSteps");
        if (stepNodes != null && stepNodes.isArray()) {
            for (int i = 0; i < stepNodes.size(); i++) {
                String step = closed(stepNodes.get(i), "/immediateSteps/" + i, p.open());
                if (step != null) steps.add(step);
            }
        }
        List<AnswerContract.Option> options = new ArrayList<>();
        JsonNode optionNodes = root.get("options");
        if (optionNodes != null && optionNodes.isArray()) {
            boolean past = false;
            for (var names = root.fieldNames(); names.hasNext(); ) {
                if (names.next().equals("options")) past = names.hasNext();
            }
            int done = past ? optionNodes.size() : optionNodes.size() - 1;
            for (int i = 0; i < done; i++) {
                JsonNode o = optionNodes.get(i);
                if (o == null || !o.isObject()) continue;
                options.add(new AnswerContract.Option(text(o.get("labelMn")), text(o.get("descriptionMn")),
                        text(o.get("costMn")), null, List.of()));
            }
        }
        return new AnswerContract(summary, steps, options, null, null, null, null, null, null, null);
    }

    private static String closed(JsonNode node, String pointer, String open) {
        return pointer.equals(open) ? null : text(node);
    }

    private static String text(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    /**
     * One text as far as it may be shown: whole once it is written, else to
     * its last whole word and short of a figure at its end; null when there
     * is nothing yet. Sets {@code held} when what would be shown fails.
     */
    private String shown(JsonNode node, String pointer, String open, AnswerValidator.Figures figures, boolean cost) {
        if (node == null || !node.isTextual()) return null;
        String text = node.asText();
        if (pointer.equals(open)) text = withoutTrailingFigure(toLastWord(text));
        text = figures.withDayBasis(text.strip());
        if (text.isEmpty()) return null;
        String problem = figures.problem(text);
        if (problem == null && cost) problem = figures.costProblem(text);
        if (problem == null) problem = ScriptGuard.problem(text);
        if (problem != null) {
            held = true;
            return null;
        }
        // Not shown, and not held: the answer is served without it (AnswerValidator.withoutAmountsInCosts).
        if (cost && AnswerValidator.namesAnAmount(text)) return null;
        return text;
    }

    /** The text to its last white space: a word still being written is not shown. */
    static String toLastWord(String text) {
        for (int i = text.length() - 1; i >= 0; i--) {
            if (Character.isWhitespace(text.charAt(i))) return text.substring(0, i);
        }
        return "";
    }

    /**
     * The text less a figure near its end: from the first word of the last
     * run of figures (digits, number-words) when fewer than
     * {@link #WORDS_AFTER_A_FIGURE} other words follow it. "Торгууль нь 400"
     * and "400 нэгж" show "Торгууль нь"; "400 нэгжтэй тэнцэх" shows all.
     */
    static String withoutTrailingFigure(String text) {
        List<int[]> words = new ArrayList<>();
        Matcher m = WORD.matcher(text);
        while (m.find()) words.add(new int[]{m.start(), m.end()});
        int last = -1;
        for (int k = words.size() - 1; k >= 0; k--) {
            if (isFigure(text.substring(words.get(k)[0], words.get(k)[1]))) {
                last = k;
                break;
            }
        }
        if (last < 0 || words.size() - 1 - last >= WORDS_AFTER_A_FIGURE) return text;
        int first = last;
        while (first > 0 && isFigure(text.substring(words.get(first - 1)[0], words.get(first - 1)[1]))) first--;
        return text.substring(0, words.get(first)[0]).stripTrailing();
    }

    /** A word with a digit in it ("400", "7–30", "400,000₮"), or a number-word ("дөрвөн", "долоогоос"). */
    static boolean isFigure(String word) {
        if (DIGIT.matcher(word).find()) return true;
        Matcher letters = LETTERS.matcher(word);
        return letters.find() && NumberWords.isNumberWord(letters.group());
    }
}
