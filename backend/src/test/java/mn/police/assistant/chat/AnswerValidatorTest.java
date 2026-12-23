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

    // The text getArticle "returned" for part 7, with the page's line breaks.
    static final String PART_7 = "7.Тээврийн хэрэгслийг согтуурсан үедээ\nжолоодсон бол хүнийг дөрвөн зуун нэгжтэй "
            + "тэнцэх хэмжээний төгрөгөөр торгож, жолоодох эрхийг\nнэг жилийн хугацаагаар хасна.";

    AnswerContract citing(Citation c) {
        return answer(null, List.of(), List.of(), List.of(c), "Заалтыг доор харуулав.");
    }

    @Test
    void aQuoteIsTheModelsOnlyWhenItIsTheReturnedTextWordForWordElseTheProvisionsOpening() {
        ledger.sawChunk("zorchil:14.7:p7", PART_7);

        // Verbatim, across a line break of the page, in the model's own quotation marks.
        var kept = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7",
                "«согтуурсан үедээ жолоодсон бол хүнийг дөрвөн зуун нэгжтэй»", "Согтуугаар жолоодсон тохиолдол.")), ledger);
        assertThat(kept.ok()).isTrue();
        assertThat(kept.answer().citations().get(0).quote())
                .isEqualTo("«согтуурсан үедээ жолоодсон бол хүнийг дөрвөн зуун нэгжтэй»");

        // Words left out with an ellipsis: both pieces are in the text.
        var elided = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7",
                "согтуурсан үедээ жолоодсон бол … жолоодох эрхийг нэг жилийн хугацаагаар хасна.", "…")), ledger);
        assertThat(elided.answer().citations().get(0).quote()).isNotNull();

        // The same two pieces the other way round are not what the provision
        // says: the provision's own opening is shown instead.
        var rearranged = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7",
                "жолоодох эрхийг нэг жилийн хугацаагаар хасна … согтуурсан үедээ жолоодсон бол", "…")), ledger);
        assertThat(rearranged.ok()).isTrue();
        assertThat(rearranged.answer().citations().get(0).quote()).isEqualTo(PART_7);

        // A paraphrase with a changed amount: served, but not as the law's wording.
        var paraphrase = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7",
                "согтуугаар жолоодсон бол хүнийг таван зуун нэгжээр торгоно", "…")), ledger);
        assertThat(paraphrase.ok()).isTrue();
        assertThat(paraphrase.answer().citations().get(0).quote()).isEqualTo(PART_7)
                .doesNotContain("таван зуун");

        // Too short to prove anything, or no quote at all (the model is no
        // longer asked for one): the opening. A chunk whose text no tool
        // returned: nothing.
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7", "бол", "…")),
                ledger).answer().citations().get(0).quote()).isEqualTo(PART_7);
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", null, null, null, "…")),
                ledger).answer().citations().get(0).quote()).isEqualTo(PART_7);
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7",
                "согтуурсан үедээ жолоодсон бол", "…")), ledger).answer().citations().get(0).quote()).isNull();
    }

    @Test
    void theOpeningOfAProvisionLeavesOutItsHeadingLineAndStopsAtAWord() {
        // The heading line the loader puts before a sub-chunk, of either kind.
        assertThat(AnswerValidator.opening("7.3 дугаар зүйл. Албадлагын арга хэмжээ авах\n10.Албадан эмчлэх тухай."))
                .isEqualTo("10.Албадан эмчлэх тухай.");
        assertThat(AnswerValidator.opening("Нэг. Нийтлэг үндэслэл > 1.2\n1.2. Энэ дүрэмд хэрэглэсэн нэр томьёо."))
                .isEqualTo("1.2. Энэ дүрэмд хэрэглэсэн нэр томьёо.");
        // A first line that is the provision itself stays.
        assertThat(AnswerValidator.opening("17.2. Төмөр замын гарамд ойртон ирсэн жолооч\nхурдаа хасна."))
                .isEqualTo("17.2. Төмөр замын гарамд ойртон ирсэн жолооч\nхурдаа хасна.");
        // Long: cut at the last space before the limit, marked.
        String words = "үг ".repeat(200).strip();
        String cut = AnswerValidator.opening(words);
        assertThat(cut).endsWith("үг…").hasSizeLessThanOrEqualTo(AnswerValidator.OPENING_CHARS + 1);
        assertThat(words).startsWith(cut.substring(0, cut.length() - 1));
        // Nothing to show.
        assertThat(AnswerValidator.opening(null)).isNull();
        assertThat(AnswerValidator.opening(" \n ")).isNull();
        // A chunk that is its heading alone: that is all there is to show.
        assertThat(AnswerValidator.opening("14.7 дугаар зүйл. Гарчиг\n ")).isEqualTo("14.7 дугаар зүйл. Гарчиг");
    }

    @Test
    void theLawAndArticleOfACitationComeFromItsChunkId() {
        ledger.sawChunk("zorchil_shalgan:1.12:p2", "2.Шийтгэлд гомдол гаргана.");
        var r = AnswerValidator.validate(citing(new Citation("zorchil_shalgan:1.12:p2", "zorchil", "14.8",
                null, "Гомдол гаргах эрх.")), ledger);
        assertThat(r.ok()).isTrue();
        Citation served = r.answer().citations().get(0);
        assertThat(served.lawId()).isEqualTo("zorchil_shalgan");
        assertThat(served.article()).isEqualTo("1.12");
        assertThat(served.whyRelevant()).isEqualTo("Гомдол гаргах эрх.");
    }

    @Test
    void aFigureInWhyACitationIsRelevantIsCheckedLikeAnyProse() {
        var r = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7", null,
                "Энэ заалтаар 250 нэгжээр торгоно.")), ledger);
        assertThat(r.ok()).isFalse();
        assertThat(r.reason()).contains("250");
        // A figure a tool did return may be restated there.
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7", null,
                "Энэ заалтаар 400 нэгжээр торгоно.")), ledger).ok()).isTrue();
    }

    // The first answer a real model gave (2026-12-23): calculatePenalty had
    // returned 400 units for drunk driving, and the summary gave the fine of
    // the provision next to it, in words as the law writes it.
    @Test
    void aFineWrittenInWordsThatNoToolReturnedIsRefused() {
        var r = AnswerValidator.validate(answer(DRUNK, List.of(), null,
                List.of(cite("zorchil:14.7:p1")),
                "Согтуугаар жолоо барьсан тохиолдолд хүнийг хорин нэгжтэй тэнцэх хэмжээний "
                        + "төгрөгөөр, хуулийн этгээдийг хоёр зуун нэгжтэй тэнцэх хэмжээний "
                        + "төгрөгөөр торгоно."), ledger);
        assertThat(r.ok()).isFalse();
        assertThat(r.reason()).contains("хорин нэгжтэй");
    }

    @Test
    void recordedSanctionsMayBeRestatedInWords() {
        var r = AnswerValidator.validate(answer(DRUNK, List.of(),
                List.of(appealOption("Ажлын таван өдрийн дотор, зардалгүй")),
                List.of(cite("zorchil:14.7:p1")),
                "Хүнийг дөрвөн зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр, өөрөөр хэлбэл дөрвөн зуун "
                        + "мянган төгрөгөөр торгож, жолоодох эрхийг нэг жилийн хугацаагаар хасна, "
                        + "эсхүл долоогоос гуч хоногийн хугацаагаар баривчилна. "
                        + "Нэг нэгж нь нэг мянган төгрөг."), ledger);
        assertThat(r.reason()).isNull();
    }

    @Test
    void moneyAndDurationsWrittenInWordsAreCheckedLikeDigits() {
        var money = AnswerValidator.validate(answer(null, List.of(),
                List.of(appealOption("Гомдол гаргахад тавин мянган төгрөгийн хураамжтай")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(money.reason()).contains("тавин мянган төгрөгийн");

        var window = AnswerValidator.validate(answer(null, List.of(),
                List.of(appealOption("Арван дөрөв хоногийн дотор")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(window.reason()).contains("арван дөрөв хоногийн");

        // The lower end of a range is a figure as well.
        var range = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "Гурваас гуч хоног баривчилна."), ledger);
        assertThat(range.reason()).contains("гурваас гуч хоног");
    }

    @Test
    void aDurationBeforeAnInflectedDayIsChecked() {
        // "өдрийн" drops the vowel of "өдөр"; it is how a window is usually said.
        var r = AnswerValidator.validate(answer(null, List.of(),
                List.of(appealOption("Ажлын 10 өдрийн дотор")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("10 өдр");
    }

    @Test
    void numberWordsThatCountSomethingElseAreLeftAlone() {
        var r = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")),
                "Хоёр жолооч хоёулаа буруутай бол нэг талаас гомдол гаргаж болно. "
                        + "Нэгжлэг хийх, арван найман нас хүрээгүй хүнийг жолоодуулах тухай заалт биш."), ledger);
        assertThat(r.reason()).isNull();
    }

    @Test
    void anAnswerThatDriftsOutOfMongolianIsRefused() {
        var russian = AnswerValidator.validate(answer(null, List.of(), null, List.of(cite("zorchil:14.7:p1")),
                "Вы можете обжаловать постановление в течение пяти рабочих дней."), ledger);
        assertThat(russian.reason()).isEqualTo("not Mongolian: Russian words");

        Option english = new Option("Гомдол гаргах", "You can file an appeal with the court.", "…", null,
                List.of("zorchil:14.7:p1"));
        var drift = AnswerValidator.validate(answer(null, List.of(), List.of(english),
                List.of(cite("zorchil:14.7:p1")), "Гомдол гаргаж болно."), ledger);
        assertThat(drift.reason()).startsWith("not Mongolian:");

        var chinese = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7", null,
                "Энэ заалт 酒后驾驶 тухай.")), ledger);
        assertThat(chinese.reason()).isEqualTo("not Mongolian: letters of the han script");
        // The reason names the rule, never the text: it is logged, and the text restates the question.
        assertThat(chinese.reason()).doesNotContain("酒");
    }

    @Test
    void mongolianWithANameOrALinkIsServed() {
        var r = AnswerValidator.validate(answer(null, List.of(), null, List.of(cite("zorchil:14.7:p1")),
                "Toyota Prius-аар зам тээврийн осол гаргасан гэж ойлголоо. Дэлгэрэнгүйг "
                        + "https://legalinfo.mn/mn/detail?lawId=12695 хаягаас, мэдэгдлийг SMS-ээр авна."), ledger);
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
