package mn.police.assistant.chat;

import mn.police.assistant.chat.AnswerContract.Citation;
import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.AnswerContract.Option;
import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import mn.police.assistant.tools.LawTools;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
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
 *   <li>A money or duration figure in the prose fields (summary, steps,
 *       option text and cost, escalation, a citation's "why relevant") is one
 *       a tool returned, whether it is written in digits ("400 нэгж") or in
 *       words as the law writes it ("дөрвөн зуун нэгж", {@link NumberWords}).
 *       That is where an option's "costs 50 000₮", or a fine read out of a
 *       neighbouring provision, would otherwise bypass the structured check
 *       entirely.</li>
 *   <li>Each of those prose fields is in Mongolian ({@link ScriptGuard}): a
 *       model drifting into Russian, English or Chinese mid-answer is
 *       refused, not served to someone who may not read it.</li>
 * </ul>
 *
 * <p>A citation is shown to the citizen as the law itself, so what it says
 * about the law is not left to the model either. These two are repairs, not
 * refusals, because the right value is known:
 *
 * <ul>
 *   <li>Its law and article are read from the chunk id (always
 *       {@code law:article[:part]}), whatever the model wrote next to it.</li>
 *   <li>Its quote is the model's only when it is, word for word, in the text
 *       the tool returned for that chunk; otherwise it is the opening of that
 *       text ({@link #opening}). A paraphrase in quotation marks would be
 *       read as the wording of the law. The model is no longer asked for a
 *       quote at all (ChatService.modelFormat), so the opening is the rule:
 *       of the part the model named, when the text has that part.</li>
 *   <li>Its "why relevant" is dropped when it is the provision copied out,
 *       and cut when it is long ({@link #relevance}).</li>
 * </ul>
 *
 * <p>An option's link to a deadline no tool returned is dropped too: the
 * option then links none. The deadlines shown are the service's, so a link
 * that is dropped shows nothing in their place.
 *
 * <p>Three more repairs of what the figure checks let through, each seen on
 * Ollama in one answer about drunk driving (README item 43):
 *
 * <ul>
 *   <li>A provision cited twice, same chunk and part, is shown once.</li>
 *   <li>A count of days the tools return only as working days, or only as
 *       calendar days, is said so ({@link Figures#withDayBasis}). A duration
 *       must also be of the unit the tool returned: "5 сар" is not the five
 *       days to appeal.</li>
 *   <li>An option's cost that names an amount is dropped
 *       ({@link #withoutAmountsInCosts}): the amount is the fine, which the
 *       service shows, written as what the option costs.</li>
 * </ul>
 *
 * <p>The penalty and the deadlines are not the model's at all: they are
 * chosen from what calculatePenalty and getDeadlines returned
 * ({@link #penaltyFor}, {@link #deadlinesFor}), and whatever the model wrote
 * there is ignored. The prose checks run on the answer as it will be served.
 */
public final class AnswerValidator {

    private AnswerValidator() {}

    public record Result(AnswerContract answer, String reason) {
        public boolean ok() { return reason == null; }

        static Result fail(String reason) { return new Result(null, reason); }
    }

    // "400 нэгж", "400 000 төгрөг", "400,000₮", "1.2 сая төгрөг", and the
    // currency's code as the 4B wrote it: "1000000 МАН" (2026-12-24), MNT,
    // МНТ, each a word of its own ("5 манай" is not money).
    private static final Pattern MONEY = Pattern.compile(
            "(\\d{1,3}(?:[ .,'\u00a0]\\d{3})+|\\d+(?:[.,]\\d+)?)\\s*(сая|мянга\\S*)?\\s*"
                    + "(₮|төг|нэгж|(?:mnt|мнт|ман)(?!\\p{L}))",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    // A number of four digits or more, "1000000" or "70 200": in an option's
    // cost it is an amount, whatever word follows it, or none.
    private static final Pattern LARGE_NUMBER = Pattern.compile(
            "(?<![\\d.,])(\\d{1,3}(?:[ .,'\u00a0]\\d{3})+|\\d{4,})(?!\\d)");

    // "5 ажлын өдөр", "ажлын 5 өдрийн дотор", "15 хоног", "7–30 хоног",
    // "1 жил", "2 долоо хоног", with the case ending of the unit ("rest").
    // Not after "оны" ("2026 оны 11 сарын 1" is a date, not a duration).
    private static final Pattern DURATION = Pattern.compile(
            "(?<!оны\\s)(?<![\\d.])(?:(?<pre>ажлын)\\s+)?(?<from>\\d+)(?:\\s*[-–—]\\s*(?<to>\\d+))?\\s*"
                    + "(?:(?<mid>ажлын)\\s+)?(?<unit>долоо\\s+хоног|хоног|өдөр|өдр|сар|жил)(?<rest>\\p{L}*)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** What the unit of a {@link #DURATION} counts, as getDeadlines writes it. */
    private static String unitOf(Matcher duration) {
        String unit = duration.group("unit").toLowerCase(java.util.Locale.ROOT);
        return unit.startsWith("долоо") ? "week" : NumberWords.durationUnit(unit);
    }

    /**
     * The tools' names, as the rules in the system prompt write them. No
     * answer to a citizen has a use for one: a step or an option that holds
     * one is the rules copied out.
     */
    private static final Pattern TOOL_NAME = Pattern.compile(
            "searchLaw|getArticle|calculatePenalty|getDeadlines|getProcedure|escalateToHuman");

    public static Result validate(AnswerContract a, ToolLedger ledger) {
        return validate(a, ledger, null);
    }

    /**
     * As {@link #validate(AnswerContract, ToolLedger)}, for this question:
     * the summary, the steps and the options that are the question, the
     * rules copied out or one written before are dropped
     * ({@link #withoutCopies}), and an answer with nothing left to say,
     * from the model or the tools, is refused.
     */
    public static Result validate(AnswerContract a, ToolLedger ledger, String question) {
        if (a == null) return Result.fail("unparseable model output");
        // Seen on the GPU (2026-12-24): the question as the summary, the
        // rules as the steps ("Хугацааг getDeadlines-аас авна.") and the same
        // option three times, served with confidence HIGH. It cited the
        // right provision, and its words said nothing.
        a = withoutCopies(a, question);
        if (!a.isGrounded()) return Result.fail("no citation or confidence INSUFFICIENT");
        if (a.hasUncitedOptions()) return Result.fail("option without citation");

        Set<String> seen = ledger.chunkIds();
        List<Citation> citations = new ArrayList<>();
        for (Citation c : a.citations()) {
            if (c == null || c.chunkId() == null || !seen.contains(c.chunkId())) {
                return Result.fail("citation to a chunk no tool returned: "
                        + (c == null ? null : c.chunkId()));
            }
            once(citations, asRecorded(c, ledger));
        }
        List<Option> options = new ArrayList<>();
        for (Option given : nullSafe(a.options())) {
            Option o = given.withNoDeadlineAsNull();
            for (String id : o.citationChunkIds()) {
                if (!seen.contains(id)) {
                    return Result.fail("option cites a chunk no tool returned: " + id);
                }
            }
            // Dropped, not refused. The 4B numbered its options there (1, 2,
            // 3) without calling getDeadlines, and the whole answer was
            // refused for it: 4 of the 11 refusals on the GPU (qa_log,
            // 2026-12-24). The link only picks which of the deadlines the
            // tools returned is shown (deadlinesFor), so one to none of them
            // shows nothing, and a duration the model wrote in the prose is
            // still checked against the tools (proseFigures).
            if (o.deadlineId() != null && !ledger.knowsDeadline(o.deadlineId())) o = o.withoutDeadline();
            options.add(o);
        }

        // Reviewed is for an answer an official approved (FaqService): a model
        // that writes one has not been reviewed by anyone.
        Figures figures = Figures.of(ledger);
        AnswerContract served = withDayBasis(a.withSanctions(penaltyFor(citations, ledger), deadlinesFor(options, citations, ledger))
                .withCitations(List.copyOf(citations))
                .withOptions(a.options() == null ? null : List.copyOf(options))
                .withReviewed(null), figures);
        if (saysNothing(served)) return Result.fail("the answer only restates the question");

        String prose = proseProblem(served, ledger);
        if (prose != null) return Result.fail(prose);
        return new Result(withoutAmountsInCosts(served), null);
    }

    /**
     * Adds a citation unless one of the same chunk and part is there: the
     * page would show the same provision twice. On Ollama the 4B cited 14.7
     * part 5 twice in one answer (README item 43). The first is kept, with
     * the later one's "why relevant" when it had none.
     */
    private static void once(List<Citation> citations, Citation c) {
        for (int i = 0; i < citations.size(); i++) {
            Citation kept = citations.get(i);
            if (kept.chunkId().equals(c.chunkId()) && Objects.equals(kept.part(), c.part())) {
                if (kept.whyRelevant() == null && c.whyRelevant() != null) {
                    citations.set(i, new Citation(kept.chunkId(), kept.lawId(), kept.article(), kept.part(),
                            kept.quote(), c.whyRelevant()));
                }
                return;
            }
        }
        citations.add(c);
    }

    /**
     * The answer with each count of days in its prose said as the tools say
     * it ({@link Figures#withDayBasis}): the 4B wrote "5 хоног" for an appeal
     * window of five working days, which a number check lets through (README,
     * "Not fixed yet"), while the deadline shown under it said working days.
     */
    static AnswerContract withDayBasis(AnswerContract a, Figures f) {
        List<String> steps = a.immediateSteps() == null ? null
                : a.immediateSteps().stream().map(f::withDayBasis).toList();
        List<Option> options = a.options() == null ? null : a.options().stream()
                .map(o -> new Option(f.withDayBasis(o.labelMn()), f.withDayBasis(o.descriptionMn()),
                        f.withDayBasis(o.costMn()), o.deadlineId(), o.citationChunkIds()))
                .toList();
        List<Citation> citations = a.citations() == null ? null : a.citations().stream()
                .map(c -> new Citation(c.chunkId(), c.lawId(), c.article(), c.part(), c.quote(),
                        f.withDayBasis(c.whyRelevant())))
                .toList();
        return new AnswerContract(f.withDayBasis(a.situationSummary()), steps, options, a.penalty(), a.deadlines(),
                citations, a.confidence(), f.withDayBasis(a.escalation()), a.disclaimer(), a.reviewed());
    }

    /**
     * The answer with no amount in an option's cost. No tool says what an
     * option costs: the only amounts the tools return are the fines, and the
     * service shows those under the answer (penaltyFor). Written as an
     * option's cost, the fine passes the figure check and says what the law
     * does not: on Ollama the 4B wrote that an appeal costs "400,000
     * төгрөг", the fine (README item 43). An amount no tool returned is
     * refused before this (proseFigures), as anywhere else in the prose.
     */
    static AnswerContract withoutAmountsInCosts(AnswerContract a) {
        if (a.options() == null || a.options().stream().noneMatch(o -> namesAnAmount(o.costMn()))) return a;
        return a.withOptions(a.options().stream()
                .map(o -> namesAnAmount(o.costMn())
                        ? new Option(o.labelMn(), o.descriptionMn(), null, o.deadlineId(), o.citationChunkIds())
                        : o)
                .toList());
    }

    /** True when {@code text} names an amount: of money or of fine units, in digits or in words, or a large number. */
    static boolean namesAnAmount(String text) {
        if (text == null) return false;
        return MONEY.matcher(text).find() || LARGE_NUMBER.matcher(text).find()
                || NumberWords.figures(text).stream().anyMatch(f -> f.kind() != NumberWords.Kind.DURATION);
    }

    /**
     * Why the answer's prose is refused, or null: a figure no tool returned
     * (proseFigures), else a text not in Mongolian. Of a whole answer here,
     * and of what the model has finished writing while it writes
     * (ChatService.refusedAlready).
     */
    static String proseProblem(AnswerContract a, ToolLedger ledger) {
        String figures = proseFigures(a, ledger);
        if (figures != null) return figures;
        for (String text : proseFields(a)) {
            String drift = ScriptGuard.problem(text);
            if (drift != null) return "not Mongolian: " + drift;
        }
        return null;
    }

    /**
     * The answer less what is not the model's own words about this question:
     * a summary, an escalation, a step or an option that is the question
     * itself, the rules copied out (a tool's name in it) or a word of the
     * schema's (an escalation of "INSUFFICIENT", "NO" or "MÉDIO",
     * 2026-12-24), and a step or an option written before. Repairs, not
     * refusals: what is left is
     * still checked as any answer is, and an option dropped takes nothing
     * with it that is not shown elsewhere (the deadlines and the penalty are
     * the service's).
     */
    static AnswerContract withoutCopies(AnswerContract a, String question) {
        String asked = question == null ? null : plain(question);
        // The page then opens with the steps, or what the tools returned.
        // For something that happened the summary is meant to restate it
        // (AnswerContract), but in the model's own words: the question word
        // for word tells the reader nothing about whether it was understood.
        String summary = notTheModels(a.situationSummary(), asked) ? null : a.situationSummary();
        // When to stop reading and ask a person takes a sentence: a word or
        // two is a value the model put there ("мэдэхгүй", "Mэдэхгүй", "NO").
        String escalation = notTheModels(a.escalation(), asked) || plain(a.escalation()).split(" ").length <= 2
                ? null : a.escalation();
        Set<String> written = new HashSet<>();
        List<String> steps = a.immediateSteps() == null ? null : new ArrayList<>();
        for (String s : nullSafe(a.immediateSteps())) {
            if (!plain(s).isEmpty() && !notTheModels(s, asked) && written.add(plain(s))) steps.add(s);
        }
        List<Option> options = a.options() == null ? null : new ArrayList<>();
        Set<String> offered = new HashSet<>();
        for (Option o : nullSafe(a.options())) {
            boolean copiedOut = Stream.of(o.labelMn(), o.descriptionMn(), o.costMn())
                    .anyMatch(t -> notTheModels(t, asked));
            if (!copiedOut && offered.add(plain(o.labelMn()) + "|" + plain(o.descriptionMn()))) options.add(o);
        }
        return new AnswerContract(summary, steps, options, a.penalty(), a.deadlines(),
                a.citations(), a.confidence(), escalation, a.disclaimer(), a.reviewed());
    }

    /**
     * No summary, step or option left, and no penalty or deadline from the
     * tools: the citations alone, which the reader was shown already (the
     * search with the question, ChatService.conversation).
     */
    private static boolean saysNothing(AnswerContract a) {
        return plain(a.situationSummary()).isEmpty() && nullSafe(a.immediateSteps()).isEmpty()
                && nullSafe(a.options()).isEmpty() && a.penalty() == null && nullSafe(a.deadlines()).isEmpty();
    }

    /**
     * Some text, but the question, a text with a tool's name in it, or a
     * word or two with no Cyrillic letter (a value of the schema's, not a
     * sentence); false for none at all. A sentence in another language is
     * not dropped here: ScriptGuard refuses the answer for it. Not any
     * sentence of the rules: some are what the model is told to tell the
     * reader (rule 10, get medical and police help first; rule 4, ask the
     * office when the clock starts), and the words of those are an answer's.
     */
    private static boolean notTheModels(String text, String asked) {
        String p = plain(text);
        if (p.isEmpty()) return false;
        boolean token = p.split(" ").length <= 2
                && text.codePoints().noneMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.CYRILLIC);
        return token || p.equals(asked) || TOOL_NAME.matcher(text).find();
    }

    /**
     * The text in lower case, its letters and digits only, one space between
     * words: what two texts that say the same in the same words have in
     * common, whatever their punctuation, case and line breaks.
     */
    static String plain(String text) {
        if (text == null) return "";
        return text.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /**
     * The calculatePenalty result the answer shows: that of the first
     * provision it cites (same law and article) that one was asked for; null
     * when there is none. A range for a provision the answer does not cite
     * would stand under it with nothing to read it against. The model is not
     * asked to copy it: copying was where it wrote zeros or a figure no tool
     * returned.
     *
     * <p>The service asks for the fines of what its search found
     * (ChatService.conversation), so an answer may cite several provisions
     * with one. The first cited is the one the answer is about: asked about
     * drunk driving, the 4B cited 14.7 part 5, then 27.10 part 5 and 27.2 of
     * the criminal code (railways), and the last of those, 27 000 units, was
     * shown (2026-12-25). Of the calls for the provision, one for the part
     * cited (the citation's, else its chunk's, zorchil:14.7:p5), else one for
     * its whole article: two parts of 14.7 found together are two calls for
     * 14.7.
     *
     * <p>Another part's call is another offence's fine, and none is shown:
     * 14.7 part 23 (a red light) has no row, and for it part 14's (brakes,
     * 25 units) was shown, the last call for 14.7 (README item 50). Nor the
     * next provision's, when the one cited first sets a fine of its own,
     * which was not looked up. A provision that sets none (a rule of Дүрэм)
     * is passed over, as before.
     */
    static PenaltyRange penaltyFor(List<Citation> cited, ToolLedger ledger) {
        for (Citation c : cited) {
            String part = partCited(c);
            PenaltyRange last = null, ofPart = null, ofArticle = null;
            for (ToolLedger.PenaltyCall call : ledger.penaltyCalls()) {
                if (!Objects.equals(call.law(), c.lawId()) || !Objects.equals(call.article(), c.article())) continue;
                last = call.range();
                String called = topLevel(call.part());
                if (called == null) ofArticle = call.range();
                else if (called.equals(part)) ofPart = call.range();
            }
            if (part == null) {
                if (last != null) return last;
                continue;
            }
            if (ofPart != null) return ofPart;
            if (ofArticle != null) return ofArticle;
            if (last != null || setsAFine(ledger.chunkText(c.chunkId()).orElse(null))) return null;
        }
        return null;
    }

    /** True when {@code text} names an amount in words, as the law writes a fine ("хорин нэгжтэй"). */
    static boolean setsAFine(String text) {
        return text != null && NumberWords.figures(text).stream().anyMatch(f -> f.kind() != NumberWords.Kind.DURATION);
    }

    /** The part a citation names, as a part ("5" of "5.3"), else its chunk's; null when neither. */
    static String partCited(Citation c) {
        String part = c.part();
        if ((part == null || part.isBlank()) && c.chunkId() != null) {
            int p = c.chunkId().lastIndexOf(":p");
            if (p >= 0) part = c.chunkId().substring(p + 2).replaceFirst("-\\d+$", "");
        }
        return topLevel(part);
    }

    /** "5" of "5.3" and of "5"; null for null or blank. */
    static String topLevel(String part) {
        if (part == null || part.isBlank()) return null;
        return part.strip().split("\\.", 2)[0];
    }

    /**
     * The getDeadlines results the answer shows: those its options link, in
     * their order, then, for each call none of whose deadlines is linked,
     * the first of that call's set by a provision the answer cites, else the
     * call's first, which is its shortest window
     * (ProcedureRepository.deadlines): someone who asked only about the fine
     * still needs to know the appeal window. A call for "other" is shown only
     * through its links: that kind holds everything that has no kind of its
     * own, and its shortest window says nothing about the question.
     *
     * <p>A cited provision's first: getDeadlines("appeal") serves the
     * complaint to a prosecutor (Зөрчил шалган шийдвэрлэх тухай хууль 1.12)
     * ahead of the appeal against a penalty (7.7), both five working days,
     * and the deadline names the provision it was read from.
     */
    static List<Deadline> deadlinesFor(List<Option> options, List<Citation> cited, ToolLedger ledger) {
        Set<Deadline> out = new LinkedHashSet<>();
        for (Option o : options) ledger.deadline(o.deadlineId()).ifPresent(out::add);
        Set<String> citedIds = new HashSet<>();
        cited.forEach(c -> citedIds.add(c.chunkId()));
        options.forEach(o -> citedIds.addAll(o.citationChunkIds()));
        for (List<Deadline> call : ledger.deadlineCalls()) {
            if (call.isEmpty() || "other".equals(call.get(0).kind())) continue;
            if (call.stream().anyMatch(out::contains)) continue;
            out.add(call.stream().filter(d -> citedIds.contains(d.chunkId())).findFirst().orElse(call.get(0)));
        }
        return List.copyOf(out);
    }

    /**
     * The citation with its law and article taken from the chunk id, its part
     * only when the returned text has it ({@link #partIn}), as its quote the
     * model's only when it is the returned text verbatim, else the opening of
     * that part, or of that text, and its "why relevant" as {@link #relevance}
     * leaves it.
     */
    static Citation asRecorded(Citation c, ToolLedger ledger) {
        String[] id = c.chunkId().split(":", 3);
        boolean wellFormed = id.length >= 2 && !id[0].isBlank() && !id[1].isBlank();
        String article = wellFormed ? id[1] : c.article();
        String text = ledger.chunkText(c.chunkId()).orElse(null);
        String part = partIn(c.part(), article, text);
        String quote = verbatim(c.quote(), text) ? c.quote().strip()
                : opening(part == null ? text : fromPart(text, part));
        return new Citation(c.chunkId(), wellFormed ? id[0] : c.lawId(), article, part, quote,
                relevance(c.whyRelevant(), text));
    }

    /** Characters of a citation's "why relevant" served; the model is asked for fewer (ChatService.WHY_ASKED). */
    static final int WHY_CHARS = 160;

    /**
     * The model's "why relevant" as served: null when it is the cited text
     * copied out ({@link #verbatim}), which is no reason and is shown above
     * it as the law's own words anyway; else cut at a word near
     * {@link #WHY_CHARS}. Asked for one short sentence, the model on the small
     * GPU still copied whole provisions into it, hundreds of characters a
     * citation, and a figure in a copy that no tool returned refused the
     * answer.
     */
    static String relevance(String why, String text) {
        if (why == null || why.isBlank() || verbatim(why, text)) return null;
        String s = why.strip();
        if (s.length() <= WHY_CHARS) return s;
        int cut = s.lastIndexOf(' ', WHY_CHARS);
        return s.substring(0, cut > WHY_CHARS / 2 ? cut : WHY_CHARS).strip() + "…";
    }

    /**
     * The part the model named, as printed ("5", "5.3"), when a line of the
     * returned text opens with it; else null. A chunk of a long article holds
     * several parts (14.7:p1 holds 1 to 6): without the part, the citation
     * showed part 1's words under an answer about part 5. The model writes
     * "14.7.5" or "5 дахь хэсэг" as well as "5"; all three are part 5. A part
     * the text does not have is dropped, never shown: the site shows it as
     * the law's own numbering.
     */
    static String partIn(String named, String article, String text) {
        if (named == null || named.isBlank() || text == null) return null;
        String p = LawTools.normalizePart(article, named);
        return p != null && !p.isEmpty() && partLine(p).matcher(text).find() ? p : null;
    }

    /** The text from the line that opens with {@code part}. */
    static String fromPart(String text, String part) {
        Matcher m = partLine(part).matcher(text);
        return m.find() ? text.substring(m.start()) : text;
    }

    /** "5." opening a line, not "5.1." (an item of part 5) nor "51.". */
    private static Pattern partLine(String part) {
        return Pattern.compile("(?m)^" + Pattern.quote(part) + "\\.(?![0-9⁰¹²³⁴⁵⁶⁷⁸⁹])");
    }

    /** Characters of a provision shown under a citation the model did not quote. */
    static final int OPENING_CHARS = 280;
    /** The line the loader puts before a chunk: "7.3 дугаар зүйл. …", "Нэг. Нийтлэг үндэслэл > 1.2". */
    private static final Pattern HEADING_LINE = Pattern.compile("(?:дугаар|дүгээр) зүйл\\.|\\S > \\S");

    /**
     * The start of the text a tool returned for a chunk, cut at a word near
     * {@link #OPENING_CHARS}: the law's own words by construction, written by
     * no model. The model is not asked to quote (copying provisions out was
     * most of what it wrote, minutes of it on a CPU). The heading line is left
     * out: the citation's label already names the article. Null when no text
     * was returned for the chunk.
     */
    public static String opening(String text) {
        if (text == null || text.isBlank()) return null;
        String body = text.strip();
        int nl = body.indexOf('\n');
        if (nl > 0 && HEADING_LINE.matcher(body.substring(0, nl)).find()) body = body.substring(nl + 1).strip();
        if (body.isEmpty()) return null;
        if (body.length() <= OPENING_CHARS) return body;
        int cut = body.lastIndexOf(' ', OPENING_CHARS);
        return body.substring(0, cut > OPENING_CHARS / 2 ? cut : OPENING_CHARS).strip() + "…";
    }

    // The model's way of leaving words out of a quotation.
    private static final Pattern ELLIPSIS = Pattern.compile("…|\\.{3,}");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final String QUOTE_MARKS = "«»“”„\"'‘’";
    /** Shorter than this, "verbatim" proves nothing: any two letters are in every article. */
    private static final int MIN_QUOTE_CHARS = 12;

    /**
     * True when every piece of {@code quote} (the parts between ellipses,
     * without surrounding quotation marks) occurs in {@code text}, in the
     * order quoted, comparing with whitespace collapsed: the corpus breaks
     * lines where the page did. In order, because pieces rearranged around an
     * ellipsis can say what the provision does not.
     */
    static boolean verbatim(String quote, String text) {
        if (quote == null || text == null) return false;
        String hay = squash(text);
        int matched = 0;
        int from = 0;
        for (String piece : ELLIPSIS.split(quote)) {
            String p = squash(unquote(piece));
            if (p.isEmpty()) continue;
            int at = hay.indexOf(p, from);
            if (at < 0) return false;
            from = at + p.length();
            matched += p.length();
        }
        return matched >= MIN_QUOTE_CHARS;
    }

    private static String squash(String s) {
        return SPACE.matcher(s).replaceAll(" ").strip();
    }

    private static String unquote(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (Character.isWhitespace(s.charAt(start)) || QUOTE_MARKS.indexOf(s.charAt(start)) >= 0)) start++;
        while (end > start && (Character.isWhitespace(s.charAt(end - 1)) || QUOTE_MARKS.indexOf(s.charAt(end - 1)) >= 0)) end--;
        return s.substring(start, end);
    }

    /** Null when every figure in the prose traces to a tool result. */
    static String proseFigures(AnswerContract a, ToolLedger ledger) {
        Figures figures = Figures.of(ledger);
        for (String text : proseFields(a)) {
            String problem = figures.problem(text);
            if (problem != null) return problem;
        }
        for (Option o : nullSafe(a.options())) {
            String problem = figures.costProblem(o.costMn());
            if (problem != null) return problem;
        }
        return null;
    }

    /**
     * The amounts and durations the tools returned, which the prose may name
     * (proseFigures), and the check of one text against them: of a whole
     * answer here, and of what the model has written so far while it writes
     * (AnswerDraft).
     */
    static final class Figures {
        private final Set<BigDecimal> units = new HashSet<>();
        private final Set<BigDecimal> money = new HashSet<>();
        private final Set<Span> durations = new HashSet<>();

        /**
         * A duration a tool returned: how many, of what ("day", "week",
         * "month", "year"), and of days whether they are working days. Twelve
         * months are a year and seven days a week, so a text may say either.
         */
        private record Span(long value, String unit, boolean working) {}

        static Figures of(ToolLedger ledger) {
            Figures f = new Figures();
            f.units.add(BigDecimal.ONE);
            ledger.mntPerUnit().ifPresent(m -> f.money.add(BigDecimal.valueOf(m)));
            for (PenaltyRange p : ledger.penalties()) {
                addInt(f.units, p.unitsMin());
                addInt(f.units, p.unitsMax());
                addLong(f.money, p.mntMin());
                addLong(f.money, p.mntMax());
                f.span(p.detentionDaysMin(), "day", false);
                f.span(p.detentionDaysMax(), "day", false);
                f.span(p.licenceMonthsMin(), "month", false);
                f.span(p.licenceMonthsMax(), "month", false);
            }
            for (Deadline d : ledger.deadlines()) f.span(d.value(), d.unit(), "working".equals(d.dayBasis()));
            return f;
        }

        private void span(Integer value, String unit, boolean working) {
            if (value == null || unit == null) return;
            long v = value;
            boolean days = unit.equals("day");
            durations.add(new Span(v, unit, days && working));
            switch (unit) {
                case "day" -> { if (!working && v % 7 == 0) durations.add(new Span(v / 7, "week", false)); }
                case "week" -> durations.add(new Span(v * 7, "day", false));
                case "month" -> { if (v % 12 == 0) durations.add(new Span(v / 12, "year", false)); }
                case "year" -> durations.add(new Span(v * 12, "month", false));
                default -> { }
            }
        }

        /** True when a tool returned {@code digits} of {@code unit}, of working days or not. */
        private boolean returned(String digits, String unit) {
            long v;
            try {
                v = Long.parseLong(digits);
            } catch (NumberFormatException e) {
                return false;
            }
            return returned(v, unit);
        }

        private boolean returned(long v, String unit) {
            return durations.contains(new Span(v, unit, false)) || durations.contains(new Span(v, unit, true));
        }

        /**
         * Whether the tools count each of these numbers of days as working
         * days: true when every one is returned only as working days, false
         * when only as calendar days, null when a number is returned as both,
         * or not at all (which {@link #problem} refuses).
         */
        private Boolean workingDays(String... digits) {
            Boolean basis = null;
            for (String n : digits) {
                if (n == null) continue;
                long v;
                try {
                    v = Long.parseLong(n);
                } catch (NumberFormatException e) {
                    return null;
                }
                boolean working = durations.contains(new Span(v, "day", true));
                boolean calendar = durations.contains(new Span(v, "day", false));
                if (working == calendar) return null;
                if (basis != null && basis != working) return null;
                basis = working;
            }
            return basis;
        }

        /**
         * {@code text} with each count of days in digits said as the tools
         * count it, when they return that number only as working days or only
         * as calendar days: "5 хоногийн дотор" becomes "ажлын 5 өдрийн дотор"
         * for an appeal window of five working days, and "ажлын 15 өдөр" "15
         * өдөр" for 15 calendar days to pay a fine. Five working days and five
         * days are different dates. A number returned as both, or not at all,
         * is left as written. A count written out in words is checked by its
         * number and unit only ({@link #problem}): the 4B writes digits, and
         * where it copies the law's words it copies "ажлын" with them.
         */
        String withDayBasis(String text) {
            if (text == null) return null;
            Matcher d = DURATION.matcher(text);
            StringBuilder out = null;
            int last = 0;
            while (d.find()) {
                if (!unitOf(d).equals("day")) continue;
                boolean written = d.group("pre") != null || d.group("mid") != null;
                Boolean working = workingDays(d.group("from"), d.group("to"));
                if (working == null || working == written) continue;
                if (out == null) out = new StringBuilder();
                out.append(text, last, d.start());
                String count = text.substring(d.start("from"), d.end(d.group("to") != null ? "to" : "from"));
                if (working) {
                    out.append(sentenceStarts(text, d.start()) ? "Ажлын " : "ажлын ")
                            .append(count).append(' ').append(asWorkingDays(d.group("unit"), d.group("rest")));
                } else {
                    out.append(count).append(' ').append(d.group("unit")).append(d.group("rest"));
                }
                last = d.end();
            }
            return out == null ? text : out.append(text, last, text.length()).toString();
        }

        /** Null when every amount and duration in {@code text} is one the tools returned; else which is not. */
        String problem(String text) {
            if (text == null) return null;
            Matcher m = MONEY.matcher(text);
            while (m.find()) {
                BigDecimal v = amount(m.group(1), m.group(2));
                boolean isUnits = m.group(3).equalsIgnoreCase("нэгж");
                if (v == null || !(isUnits ? units : money).contains(v)) {
                    return "figure in text not returned by calculatePenalty: " + m.group();
                }
            }
            // Of the unit the text says: "5 сар" is not the five days to appeal.
            Matcher d = DURATION.matcher(text);
            while (d.find()) {
                for (String g : new String[]{"from", "to"}) {
                    if (d.group(g) != null && !returned(d.group(g), unitOf(d))) {
                        return "duration in text not returned by a tool: " + d.group();
                    }
                }
            }
            // The same figures written out, as the law writes them.
            for (NumberWords.Figure f : NumberWords.figures(text)) {
                BigDecimal v = BigDecimal.valueOf(f.value());
                switch (f.kind()) {
                    case UNITS, MONEY -> {
                        if (!(f.kind() == NumberWords.Kind.UNITS ? units : money).contains(v)) {
                            return "figure in text not returned by calculatePenalty: " + f.words();
                        }
                    }
                    case DURATION -> {
                        if (!returned(f.value(), f.unit())) {
                            return "duration in text not returned by a tool: " + f.words();
                        }
                    }
                }
            }
            return null;
        }

        /**
         * As {@link #problem}, for an option's cost. A cost is time or money: a
         * large number in one is an amount, with a currency the patterns do not
         * know, or with none ("Тооцоолсон хэмжээ: 1000000 МАН" was served
         * before МАН was one).
         */
        String costProblem(String cost) {
            if (cost == null) return null;
            Matcher n = LARGE_NUMBER.matcher(cost);
            while (n.find()) {
                BigDecimal v = amount(n.group(1), null);
                if (v == null || !(money.contains(v) || units.contains(v))) {
                    return "figure in text not returned by calculatePenalty: " + n.group();
                }
            }
            return null;
        }
    }

    /** "хоног" with a case ending, as "өдөр" with the same: the law counts working days in "өдөр". */
    private static final java.util.Map<String, String> AS_WORKING_DAYS = java.util.Map.of(
            "", "өдөр", "ийн", "өдрийн", "т", "өдөрт", "ийг", "өдрийг", "оос", "өдрөөс",
            "оор", "өдрөөр", "той", "өдөртэй", "оо", "өдрөө", "ийнхээ", "өдрийнхөө");

    /**
     * The word for days after "ажлын": "өдөр" as it was written, "хоног" as
     * "өдөр" with its case ending ("хоногийн" "өдрийн"); "ажлын хоног" is not
     * how the law says it. An ending not known here leaves "хоног" as it is.
     */
    private static String asWorkingDays(String unit, String rest) {
        if (!unit.toLowerCase(java.util.Locale.ROOT).startsWith("хоног")) return unit + rest;
        String asDays = AS_WORKING_DAYS.get(rest.toLowerCase(java.util.Locale.ROOT));
        return asDays != null ? asDays : unit + rest;
    }

    /** True when {@code at} opens {@code text} or a sentence of it. */
    private static boolean sentenceStarts(String text, int at) {
        String before = text.substring(0, at).stripTrailing();
        return before.isEmpty() || ".!?".indexOf(before.charAt(before.length() - 1)) >= 0;
    }

    private static List<String> proseFields(AnswerContract a) {
        List<String> out = new ArrayList<>();
        Stream.of(a.situationSummary(), a.escalation()).forEach(s -> { if (s != null) out.add(s); });
        nullSafe(a.immediateSteps()).forEach(s -> { if (s != null) out.add(s); });
        for (Option o : nullSafe(a.options())) {
            Stream.of(o.labelMn(), o.descriptionMn(), o.costMn())
                    .forEach(s -> { if (s != null) out.add(s); });
        }
        // A quote is checked against the law's own text instead (asRecorded).
        nullSafe(a.citations()).forEach(c -> { if (c.whyRelevant() != null) out.add(c.whyRelevant()); });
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
