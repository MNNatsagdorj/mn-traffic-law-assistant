package mn.police.assistant.chat;

import java.util.List;

/**
 * The shape the model must return.
 *
 * <p>Reworked for the advice product. The earlier version treated the fine
 * amount as the answer; here it is one field among several, and the parts
 * people actually need — what to do now, what the options are, and what clock
 * is already running — are first-class.
 *
 * <p>The important structural decision is {@link Option}. The service tells a
 * person what their choices are and what each costs them in time and money. It
 * does not tell them which to pick. "You should appeal, you have a good case"
 * is legal counsel on the specific facts of someone's matter: it is in no
 * article, cannot be grounded in a citation, and is indefensible when the
 * appeal fails, whatever the branding. Listing options with their deadlines
 * is still genuinely useful — most people do not know an appeal window exists
 * at all — and stays inside what the corpus can support.
 *
 * <p>The model writes this JSON, but it is not trusted to: {@code penalty} and
 * {@code deadlines} are chosen by the service from what the tools actually
 * returned during the request, and an answer whose figures or citations do
 * not trace to a tool result is refused (see {@link AnswerValidator}). A
 * citation's law and article are read from its chunk id, and its quote is the
 * opening of the cited text, or of the part the model named in it when that
 * part is in the text. {@code disclaimer} is overwritten with the configured
 * text. The model is not shown the fields the service fills in (the
 * disclaimer, the penalty, the deadlines, a citation's law, article and
 * quote: ChatService.modelFormat).
 */
public record AnswerContract(

        // One or two sentences in Mongolian. For something that happened, a
        // restatement, so the person can tell immediately whether they were
        // understood. For a question of fact ("what may a B licence drive?"),
        // the answer itself, from the provision cited.
        String situationSummary,

        // Do-this-now steps. Safety and time-critical actions only. Empty
        // for a question of fact.
        List<String> immediateSteps,

        // Available courses of action. Never ranked, never recommended.
        // Empty for a question of fact.
        List<Option> options,

        // Only from calculatePenalty, for a provision the answer cites. Null
        // when not applicable. Rendered under «Тооцоолсон хэмжээ».
        PenaltyRange penalty,

        // Clocks already running. Surfaced even when unasked: someone who asks
        // only about the fine still needs to know the appeal window. Only
        // from getDeadlines: those the options link, and each call's shortest.
        List<Deadline> deadlines,

        List<Citation> citations,

        Confidence confidence,

        // When to stop reading and contact a human instead.
        String escalation,

        // Fixed text under every answer. Set by the service, not the model.
        String disclaimer,

        // Set only on an answer staff wrote and an official approved, served
        // in place of the model's (FaqService), and labelled so on the page.
        // Never the model's: AnswerValidator clears it, and the model is not
        // shown it.
        Reviewed reviewed
) {

    /** The answer as the model's are built: nothing reviewed about it. */
    public AnswerContract(String situationSummary, List<String> immediateSteps, List<Option> options,
                          PenaltyRange penalty, List<Deadline> deadlines, List<Citation> citations,
                          Confidence confidence, String escalation, String disclaimer) {
        this(situationSummary, immediateSteps, options, penalty, deadlines, citations,
                confidence, escalation, disclaimer, null);
    }

    public AnswerContract withDisclaimer(String text) {
        return new AnswerContract(situationSummary, immediateSteps, options,
                penalty, deadlines, citations, confidence, escalation, text, reviewed);
    }

    public AnswerContract withSanctions(PenaltyRange p, List<Deadline> d) {
        return new AnswerContract(situationSummary, immediateSteps, options,
                p, d, citations, confidence, escalation, disclaimer, reviewed);
    }

    public AnswerContract withCitations(List<Citation> c) {
        return new AnswerContract(situationSummary, immediateSteps, options,
                penalty, deadlines, c, confidence, escalation, disclaimer, reviewed);
    }

    public AnswerContract withOptions(List<Option> o) {
        return new AnswerContract(situationSummary, immediateSteps, o,
                penalty, deadlines, citations, confidence, escalation, disclaimer, reviewed);
    }

    public AnswerContract withReviewed(Reviewed r) {
        return new AnswerContract(situationSummary, immediateSteps, options,
                penalty, deadlines, citations, confidence, escalation, disclaimer, r);
    }

    /**
     * Which reviewed answer this is: the frequent question it was written
     * for, shown with it so the reader can tell whether it is theirs, and when
     * an official approved it.
     */
    public record Reviewed(long faqId, String question, java.time.OffsetDateTime approvedAt) {}

    public record Option(String labelMn,
                         String descriptionMn,
                         // Time and money cost. Not "this is your best option".
                         String costMn,
                         // id of a Deadline returned by getDeadlines, or null.
                         Long deadlineId,
                         List<String> citationChunkIds) {

        /**
         * The model wrote 0 (or another number below 1) where it meant no
         * deadline, while the schema it was shown allowed only an integer.
         * No deadline has such an id (they count from 1), so that is read as
         * null: a link to no deadline, not one to an unknown one.
         */
        public Option withNoDeadlineAsNull() {
            return deadlineId != null && deadlineId < 1 ? withoutDeadline() : this;
        }

        /** The option linked to no deadline. */
        public Option withoutDeadline() {
            return new Option(labelMn, descriptionMn, costMn, null, citationChunkIds);
        }
    }

    public record Deadline(Long id,
                           String kind,
                           int value,
                           String unit,
                           // "calendar" or "working". Must be shown: five
                           // working days and five calendar days are different
                           // dates.
                           String dayBasis,
                           // When the clock starts. A duration without its
                           // trigger is unusable, so a null must render as an
                           // explicit "confirm the start date with the office",
                           // never be silently hidden.
                           String triggerEventMn,
                           String consequenceMn,
                           String chunkId) {}

    public record Citation(String chunkId, String lawId, String article,
                           // The part of the article meant ("5"), when the
                           // model named one that opens a line of the text
                           // the tool returned; else null. A chunk of a long
                           // article holds several parts.
                           String part,
                           String quote, String whyRelevant) {}

    /**
     * What the law prescribes for one offence, as parsed from its text.
     * Licence deprivation accompanies the fine; detention is, in Зөрчлийн
     * тухай хууль, the alternative to it ("торгох, эсхүл ... баривчлах").
     * A null {@code licenceMonthsMax} with {@code licenceDeprived} means the
     * law names no term; a null {@code licenceMonthsMin} means "up to".
     */
    public record PenaltyRange(Integer unitsMin, Integer unitsMax,
                               Long mntMin, Long mntMax,
                               boolean licenceDeprived,
                               Integer licenceMonthsMin, Integer licenceMonthsMax,
                               Integer detentionDaysMin, Integer detentionDaysMax,
                               String subject, boolean verified) {}

    public enum Confidence { HIGH, MEDIUM, LOW, INSUFFICIENT }

    public boolean isGrounded() {
        return citations != null && !citations.isEmpty()
                && confidence != null && confidence != Confidence.INSUFFICIENT;
    }

    /** An option set with no citation behind it is a validation failure, not a
     *  soft warning: that is exactly where ungrounded advice would appear. */
    public boolean hasUncitedOptions() {
        return options != null && options.stream()
                .anyMatch(o -> o == null || o.citationChunkIds() == null
                        || o.citationChunkIds().isEmpty());
    }
}
