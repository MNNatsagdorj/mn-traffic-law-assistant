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
 * {@code deadlines} are replaced by the objects the tools actually returned
 * during the request, and an answer whose numbers or citations do not trace
 * to a tool result is refused (see {@link AnswerValidator}). A citation's law
 * and article are read from its chunk id, and its quote is the opening of the
 * cited text. {@code disclaimer} is overwritten with the configured text.
 * The model is not shown the fields the service fills in (the disclaimer, a
 * citation's law, article and quote: ChatService.modelFormat).
 */
public record AnswerContract(

        // One or two sentences in Mongolian restating what happened, so the
        // person can tell immediately whether they were understood.
        String situationSummary,

        // Do-this-now steps. Safety and time-critical actions only.
        List<String> immediateSteps,

        // Available courses of action. Never ranked, never recommended.
        List<Option> options,

        // Only from calculatePenalty. Null when not applicable. Rendered
        // under «Тооцоолсон хэмжээ».
        PenaltyRange penalty,

        // Clocks already running. Surfaced even when unasked: someone who asks
        // only about the fine still needs to know the appeal window. Only
        // from getDeadlines.
        List<Deadline> deadlines,

        List<Citation> citations,

        Confidence confidence,

        // When to stop reading and contact a human instead.
        String escalation,

        // Fixed text under every answer. Set by the service, not the model.
        String disclaimer
) {

    public AnswerContract withDisclaimer(String text) {
        return new AnswerContract(situationSummary, immediateSteps, options,
                penalty, deadlines, citations, confidence, escalation, text);
    }

    public AnswerContract withSanctions(PenaltyRange p, List<Deadline> d) {
        return new AnswerContract(situationSummary, immediateSteps, options,
                p, d, citations, confidence, escalation, disclaimer);
    }

    public AnswerContract withCitations(List<Citation> c) {
        return new AnswerContract(situationSummary, immediateSteps, options,
                penalty, deadlines, c, confidence, escalation, disclaimer);
    }

    public record Option(String labelMn,
                         String descriptionMn,
                         // Time and money cost. Not "this is your best option".
                         String costMn,
                         // id of a Deadline returned by getDeadlines, or null.
                         Long deadlineId,
                         List<String> citationChunkIds) {}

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
