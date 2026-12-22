package mn.police.assistant.chat;

import mn.police.assistant.chat.AnswerContract.Citation;
import mn.police.assistant.chat.AnswerContract.Confidence;
import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.AnswerContract.Option;
import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AnswerValidatorTest {

    // What the tools "returned": drunk driving, 14.7 part 5, and the
    // 5-working-day appeal window.
    static final PenaltyRange DRUNK = new PenaltyRange(400, 400, 400_000L, 400_000L,
            true, 12, 12, 7, 30, "unknown", false);
    static final Deadline APPEAL = new Deadline(41L, "appeal", 5, "day", "working",
            "хүлээн авснаас хойш", null, "zorchil_shalgan:1.12");

    ToolLedger ledger;

    @BeforeEach
    void tools() {
        ledger = new ToolLedger(null);
        ledger.sawChunks(List.of("zorchil:14.7:p1", "zorchil:14.7:p7"));
        ledger.penalty(DRUNK, 1000);
        ledger.deadlines(List.of(APPEAL));
    }

    static AnswerContract answer(PenaltyRange p, List<Deadline> d, List<Option> o,
                                 List<Citation> c, String summary) {
        return new AnswerContract(summary, List.of("Тээврийн хэрэгсэл бүү жолоодоорой."),
                o, p, d, c, Confidence.MEDIUM, null, "model text");
    }

    static Citation cite(String id) {
        return new Citation(id, "zorchil", "14.7", "…", "…");
    }

    static Option appealOption(String cost) {
        return new Option("Гомдол гаргах", "Шийтгэлийг эсэргүүцэж болно.", cost, 41L,
                List.of("zorchil_shalgan:1.12"));
    }

    @Test
    void faithfulCopyPassesAndIsReplacedByTheRecordedObjects() {
        // The model dropped the sanctions it did not understand; the record
        // fills them back in.
        PenaltyRange copied = new PenaltyRange(400, 400, 400_000L, 400_000L,
                false, null, null, null, null, null, false);
        Deadline copiedDl = new Deadline(null, "appeal", 5, "day", "working", null, null,
                "zorchil_shalgan:1.12");
        var r = AnswerValidator.validate(answer(copied, List.of(copiedDl),
                List.of(appealOption("Ажлын 5 өдрийн дотор, зардалгүй")),
                List.of(cite("zorchil:14.7:p1")),
                "Согтуугаар жолоодсон тохиолдолд 400 нэгж буюу 400 000 төгрөгөөр торгоно."), ledger);

        assertThat(r.reason()).isNull();
        assertThat(r.answer().penalty()).isEqualTo(DRUNK);
        assertThat(r.answer().deadlines()).containsExactly(APPEAL);
    }

    @Test
    void penaltyTheToolNeverReturnedIsRefused() {
        PenaltyRange invented = new PenaltyRange(500, 500, 500_000L, 500_000L,
                true, 12, 12, null, null, "individual", false);
        var r = AnswerValidator.validate(answer(invented, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("penalty");
    }

    @Test
    void penaltyWithNoCalculatePenaltyCallIsRefused() {
        var empty = new ToolLedger(null);
        empty.sawChunks(List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(answer(DRUNK, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "…"), empty);
        assertThat(r.ok()).isFalse();
    }

    @Test
    void citationToAChunkNoToolReturnedIsRefused() {
        var r = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1"), cite("zorchil:99.1")), "…"), ledger);
        assertThat(r.reason()).contains("zorchil:99.1");
    }

    @Test
    void deadlineTheToolNeverReturnedIsRefused() {
        Deadline invented = new Deadline(null, "appeal", 14, "day", "calendar", null, null,
                "zorchil_shalgan:1.12");
        var r = AnswerValidator.validate(answer(null, List.of(invented), null,
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("deadline");
    }

    @Test
    void workingDaysCopiedAsCalendarDaysIsRefused() {
        Deadline wrongBasis = new Deadline(null, "appeal", 5, "day", "calendar", null, null,
                "zorchil_shalgan:1.12");
        var r = AnswerValidator.validate(answer(null, List.of(wrongBasis), null,
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.ok()).isFalse();
    }

    @Test
    void moneyInAnOptionCostThatNoToolReturnedIsRefused() {
        var r = AnswerValidator.validate(answer(null, List.of(),
                List.of(appealOption("Гомдол гаргахад 50 000 төгрөгийн хураамжтай")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("50 000");
    }

    @Test
    void unitsInTheSummaryThatNoToolReturnedAreRefused() {
        var r = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "Торгууль 4000 нэгж байна."), ledger);
        assertThat(r.ok()).isFalse();
    }

    @Test
    void durationInTheProseThatNoToolReturnedIsRefused() {
        var r = AnswerValidator.validate(answer(null, List.of(),
                List.of(appealOption("14 хоногийн дотор")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("14 хоног");
    }

    @Test
    void recordedSanctionsMayBeRestatedInTheProse() {
        var r = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")),
                "Жолоодох эрхийг 1 жил (12 сар) хасах, эсхүл 7–30 хоног баривчлах шийтгэлтэй. "
                        + "1 нэгж нь 1 000 төгрөг."), ledger);
        assertThat(r.reason()).isNull();
    }

    @Test
    void aDateIsNotADuration() {
        var r = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")),
                "Энэ заалтад 2026 оны 11 сарын 1-нээс өөрчлөлт орсон."), ledger);
        assertThat(r.reason()).isNull();
    }

    @Test
    void optionLinkedToAnUnknownDeadlineIsRefused() {
        Option o = new Option("Гомдол", "…", "…", 999L, List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(answer(null, List.of(), List.of(o),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("999");
    }

    @Test
    void uncitedOptionAndMissingConfidenceAreRefused() {
        Option o = new Option("Гомдол", "…", "…", null, List.of());
        assertThat(AnswerValidator.validate(answer(null, List.of(), List.of(o),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger).ok()).isFalse();

        var noConfidence = new AnswerContract("…", List.of(), List.of(), null, List.of(),
                List.of(cite("zorchil:14.7:p1")), null, null, null);
        assertThat(AnswerValidator.validate(noConfidence, ledger).ok()).isFalse();
    }

    @Test
    void extractJsonSurvivesReasoningFencesAndProse() {
        String body = "{\"situationSummary\":\"x\"}";
        assertThat(ChatService.extractJson("<think>\nhmm {not this}\n</think>\n\n```json\n"
                + body + "\n```")).isEqualTo(body);
        assertThat(ChatService.extractJson("Хариулт: " + body + " баярлалаа")).isEqualTo(body);
        assertThat(ChatService.extractJson("no json here")).isNull();
        assertThat(ChatService.extractJson(null)).isNull();
    }
}
