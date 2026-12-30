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
        ledger.sawChunks(List.of("zorchil:14.7:p1", "zorchil:14.7:p5", "zorchil:14.7:p7"));
        ledger.penalty("zorchil", "14.7", "5", DRUNK, 1000);
        ledger.deadlines(List.of(APPEAL));
    }

    static AnswerContract answer(PenaltyRange p, List<Deadline> d, List<Option> o,
                                 List<Citation> c, String summary) {
        return new AnswerContract(summary, List.of("Тээврийн хэрэгсэл бүү жолоодоорой."),
                o, p, d, c, Confidence.MEDIUM, null, "model text");
    }

    static Citation cite(String id) {
        return new Citation(id, "zorchil", "14.7", null, "…", "…");
    }

    static Option appealOption(String cost) {
        return costing("Гомдол гаргах", cost);
    }

    static Option costing(String label, String cost) {
        return new Option(label, "Шийтгэлийг эсэргүүцэж болно.", cost, 41L, List.of("zorchil_shalgan:1.12"));
    }

    @Test
    void theSanctionsShownAreTheToolsWhateverTheModelWrote() {
        // What the 4B model wrote on the GPU (2026-12-24): a penalty of zeros
        // and a "deadline" of 50 000 төгрөг. Ignored, not refused: the
        // service shows what the tools returned.
        PenaltyRange zeros = new PenaltyRange(0, 0, 0L, 0L, false, 0, 0, 0, 0, "individual", false);
        Deadline invented = new Deadline(0L, "pay_fine", 50000, "төгрөг", "calendar", null, null, null);
        var r = AnswerValidator.validate(answer(zeros, List.of(invented),
                List.of(appealOption("Ажлын 5 өдрийн дотор, зардалгүй")),
                List.of(cite("zorchil:14.7:p5")),
                "Согтуугаар жолоодсон тохиолдолд 400 нэгж буюу 400 000 төгрөгөөр торгоно."), ledger);

        assertThat(r.reason()).isNull();
        assertThat(r.answer().penalty()).isEqualTo(DRUNK);
        assertThat(r.answer().deadlines()).containsExactly(APPEAL);

        // A larger fine in the penalty field does not reach the page either.
        PenaltyRange inflated = new PenaltyRange(500, 500, 500_000L, 500_000L,
                true, 12, 12, null, null, "individual", false);
        assertThat(AnswerValidator.validate(answer(inflated, List.of(), null,
                List.of(cite("zorchil:14.7:p5")), "…"), ledger).answer().penalty()).isEqualTo(DRUNK);
    }

    @Test
    void withNoCalculatePenaltyCallThereIsNoPenaltyWhateverTheModelWrote() {
        var empty = new ToolLedger(null);
        empty.sawChunks(List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(answer(DRUNK, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "…"), empty);
        assertThat(r.ok()).isTrue();
        assertThat(r.answer().penalty()).isNull();
        assertThat(r.answer().deadlines()).isEmpty();
    }

    @Test
    void thePenaltyShownIsForAProvisionTheAnswerCites() {
        PenaltyRange wholeArticle = new PenaltyRange(20, 400, 20_000L, 400_000L,
                true, null, 12, 7, 30, "individual", false);
        PenaltyRange elsewhere = new PenaltyRange(50, 50, 50_000L, 50_000L,
                false, null, null, null, null, "individual", false);
        var l = new ToolLedger(null);
        l.sawChunks(List.of("zorchil:14.7:p1", "zorchil:14.7:p5", "zorchil:14.8:p1", "zorchil_shalgan:1.12"));
        l.penalty("zorchil", "14.7", null, wholeArticle, 1000);
        l.penalty("zorchil", "14.8", null, elsewhere, 1000);
        l.penalty("zorchil", "14.7", "5", DRUNK, 1000);

        // Of the ranges for the cited article, the whole article's: part 5's
        // is another offence's.
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "…"), l).answer().penalty()).isEqualTo(wholeArticle);
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p5")), "…"), l).answer().penalty()).isEqualTo(DRUNK);
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.8:p1")), "…"), l).answer().penalty()).isEqualTo(elsewhere);
        // None for a cited article: none shown.
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil_shalgan:1.12")), "…"), l).answer().penalty()).isNull();
    }

    @Test
    void ofTwoPartsOfOneArticleThePenaltyShownIsThePartCited() {
        // The service asks for the fine of each part its search found: drunk
        // driving (part 5) and, found with it, the phone at the wheel (part 22).
        PenaltyRange phone = new PenaltyRange(20, 20, 20_000L, 20_000L,
                false, null, null, null, null, "individual", false);
        var l = new ToolLedger(null);
        l.sawChunks(List.of("zorchil:14.7:p5", "zorchil:14.7:p22", "zorchil:14.7:p1"));
        l.penalty("zorchil", "14.7", "5", DRUNK, 1000);
        l.penalty("zorchil", "14.7", "22", phone, 1000);

        // By the chunk cited, not the call made last.
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p5")), "…"), l).answer().penalty()).isEqualTo(DRUNK);
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p22")), "…"), l).answer().penalty()).isEqualTo(phone);
        // The part a citation names (kept when the text returned has it,
        // asRecorded) comes before its chunk's; an item is its part.
        assertThat(AnswerValidator.penaltyFor(
                List.of(new Citation("zorchil:14.7:p22", "zorchil", "14.7", "5.3", "…", "…")), l)).isEqualTo(DRUNK);
        // No call for the part cited: none. The phone's fine is another
        // offence's, which the last call for the article was.
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "…"), l).answer().penalty()).isNull();
        // A call for an item (the model's "5.3") is a call for its part.
        var m = new ToolLedger(null);
        m.sawChunks(List.of("zorchil:14.7:p5"));
        m.penalty("zorchil", "14.7", "5.3", DRUNK, 1000);
        m.penalty("zorchil", "14.7", "22", phone, 1000);
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p5")), "…"), m).answer().penalty()).isEqualTo(DRUNK);
    }

    @Test
    void ofSeveralProvisionsWithAFineThePenaltyShownIsTheFirstCited() {
        // What the 4B cited asked about drunk driving (2026-12-25), each with
        // the fine the service looked up: 27.2 of the criminal code, the
        // last, is about railways.
        PenaltyRange crime = new PenaltyRange(14_000, 14_000, 14_000_000L, 14_000_000L,
                true, 12, 36, null, null, "unknown", false);
        PenaltyRange railway = new PenaltyRange(27_000, 27_000, 27_000_000L, 27_000_000L,
                false, null, null, null, null, "unknown", false);
        var l = new ToolLedger(null);
        l.penalty("zorchil", "14.7", "5", DRUNK, 1000);
        l.penalty("eruugiin", "27.10", "5", crime, 1000);
        l.penalty("eruugiin", "27.2", "1", railway, 1000);
        Citation drunk = new Citation("zorchil:14.7:p5", "zorchil", "14.7", "5", "…", "…");
        Citation afterLosingTheLicence = new Citation("eruugiin:27.10:p5", "eruugiin", "27.10", "5", "…", "…");
        Citation railways = new Citation("eruugiin:27.2", "eruugiin", "27.2", "1", "…", "…");

        assertThat(AnswerValidator.penaltyFor(List.of(drunk, afterLosingTheLicence, railways), l)).isEqualTo(DRUNK);
        assertThat(AnswerValidator.penaltyFor(List.of(afterLosingTheLicence, drunk), l)).isEqualTo(crime);
        // A first citation with no fine asked for is passed over.
        Citation noFine = new Citation("zorchil_shalgan:7.7", "zorchil_shalgan", "7.7", null, "…", "…");
        assertThat(AnswerValidator.penaltyFor(List.of(noFine, railways, drunk), l)).isEqualTo(railway);
        assertThat(AnswerValidator.penaltyFor(List.of(noFine), l)).isNull();
    }

    @Test
    void aProvisionWhoseFineWasNotLookedUpGetsNoneNotAnotherOffences() {
        // A red light (2026-12-25): 14.7 part 23 has no row, so the service
        // looked up the fines of parts 16 (sirens) and 14 (brakes) found with
        // it, and part 14's 25 units were shown for it.
        PenaltyRange sirens = new PenaltyRange(100, 100, 100_000L, 100_000L,
                false, null, null, null, null, "individual", false);
        PenaltyRange brakes = new PenaltyRange(25, 25, 25_000L, 25_000L,
                false, null, null, null, null, "individual", false);
        var l = new ToolLedger(null);
        l.sawChunk("zorchil:14.7:p23", "14.7 дугаар зүйл. Х\n23.Жолооч гэрлэн, эсхүл зохицуулагчийн дохиог зөрчин"
                + " замын хөдөлгөөнд оролцсон бол хүнийг хорин нэгжтэй хэмжээний тэнцэх хэмжээний төгрөгөөр торгоно.");
        l.sawChunk("zorchil:14.7:p16", "14.7 дугаар зүйл. Х\n16.… бол хүнийг нэг зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.");
        l.sawChunk("durem:8.9", "8.9. Гэрэл дохио нь дараахь утгатай байна:");
        l.penalty("zorchil", "14.7", "16", sirens, 1000);
        l.penalty("zorchil", "14.7", "14", brakes, 1000);
        Citation redLight = new Citation("zorchil:14.7:p23", "zorchil", "14.7", "23", "…", "…");
        Citation siren = new Citation("zorchil:14.7:p16", "zorchil", "14.7", "16", "…", "…");
        Citation rule = new Citation("durem:8.9", "durem", "8.9", null, "…", "…");

        assertThat(AnswerValidator.penaltyFor(List.of(redLight), l)).isNull();
        // Nor the next provision's: the one the answer is about sets a fine of its own.
        assertThat(AnswerValidator.penaltyFor(List.of(redLight, siren), l)).isNull();
        assertThat(AnswerValidator.penaltyFor(List.of(rule, redLight, siren), l)).isNull();
        // A rule sets none and is passed over; the part cited has its own.
        assertThat(AnswerValidator.penaltyFor(List.of(rule, siren, redLight), l)).isEqualTo(sirens);

        // Its fine in another law, not looked up, is not the next one's either.
        var m = new ToolLedger(null);
        m.sawChunk("eruugiin:27.10:p5", "27.10 дугаар зүйл. Х\n5.… хоёр мянга долоон зуун нэгжээс арван дөрвөн мянган"
                + " нэгжтэй тэнцэх хэмжээний төгрөгөөр торгох …");
        m.penalty("zorchil", "14.7", "5", DRUNK, 1000);
        Citation crime = new Citation("eruugiin:27.10:p5", "eruugiin", "27.10", "5", "…", "…");
        Citation drunk = new Citation("zorchil:14.7:p5", "zorchil", "14.7", "5", "…", "…");
        assertThat(AnswerValidator.penaltyFor(List.of(crime, drunk), m)).isNull();
        assertThat(AnswerValidator.penaltyFor(List.of(drunk, crime), m)).isEqualTo(DRUNK);
    }

    @Test
    void thePartCitedIsTheCitationsElseItsChunks() {
        assertThat(AnswerValidator.partCited(new Citation("zorchil:14.7:p5", null, null, null, null, null))).isEqualTo("5");
        assertThat(AnswerValidator.partCited(new Citation("zorchil:14.7:p5", null, null, "6", null, null))).isEqualTo("6");
        assertThat(AnswerValidator.partCited(new Citation("zorchil:14.7:p5", null, null, " 5.3 ", null, null))).isEqualTo("5");
        // A second chunk of one part (-2), and one that opens at an item.
        assertThat(AnswerValidator.partCited(new Citation("zorchil:11.33:p4-2", null, null, null, null, null))).isEqualTo("4");
        assertThat(AnswerValidator.partCited(new Citation("zorchil:13.10:p5.4", null, null, "", null, null))).isEqualTo("5");
        assertThat(AnswerValidator.partCited(new Citation("zorchil_shalgan:7.7", null, null, null, null, null))).isNull();
        assertThat(AnswerValidator.partCited(new Citation(null, null, null, null, null, null))).isNull();
    }

    static Deadline deadline(long id, String kind, int days) {
        return new Deadline(id, kind, days, "day", "calendar", null, null, "zorchil_shalgan:1.12");
    }

    @Test
    void theDeadlinesShownAreThoseTheOptionsLinkThenEachCallsShortest() {
        Deadline appeal5 = deadline(41, "appeal", 5), appeal10 = deadline(42, "appeal", 10);
        Deadline pay30 = deadline(51, "pay_fine", 30);
        Deadline other3 = deadline(61, "other", 3), other7 = deadline(62, "other", 7);
        var l = new ToolLedger(null);
        l.sawChunks(List.of("zorchil:14.7:p1"));
        l.deadlines(List.of(appeal5, appeal10));
        l.deadlines(List.of(pay30));
        l.deadlines(List.of(other3, other7));
        l.deadlines(List.of(appeal5, appeal10));   // asked twice
        l.deadlines(List.of());                     // a kind with none

        Option linksAppeal10 = new Option("Гомдол", "…", "…", 42L, List.of("zorchil:14.7:p1"));
        Option linksOther7 = new Option("Бусад", "…", "…", 62L, List.of("zorchil:14.7:p1"));
        // Linked first, in the options' order; then the shortest of each call
        // with no link; "other" only through a link; each once.
        assertThat(AnswerValidator.validate(answer(null, List.of(), List.of(linksAppeal10, linksOther7),
                List.of(cite("zorchil:14.7:p1")), "…"), l).answer().deadlines())
                .containsExactly(appeal10, other7, pay30);
        // No links: each call's shortest, without "other".
        assertThat(AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "…"), l).answer().deadlines())
                .containsExactly(appeal5, pay30);
    }

    @Test
    void citationToAChunkNoToolReturnedIsRefused() {
        var r = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1"), cite("zorchil:99.1")), "…"), ledger);
        assertThat(r.reason()).contains("zorchil:99.1");
    }

    @Test
    void moneyInAnOptionCostThatNoToolReturnedIsRefused() {
        var r = AnswerValidator.validate(answer(null, List.of(),
                List.of(appealOption("Гомдол гаргахад 50 000 төгрөгийн хураамжтай")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("50 000");
    }

    @Test
    void anAmountInAnOptionsCostIsDroppedThoughAToolReturnedIt() {
        // On Ollama (README item 43): an appeal that costs the fine.
        var r = AnswerValidator.validate(answer(null, List.of(),
                List.of(costing("Гомдол гаргах", "400,000 төгрөг"), costing("Торгууль төлөх", "Торгууль 400 нэгж"),
                        costing("Төлөх", "дөрвөн зуун мянган төгрөг"), costing("Шүүхэд хандах", "Зардалгүй"),
                        costing("Хугацаа", "Ажлын 5 өдрийн дотор")),
                List.of(cite("zorchil:14.7:p5")), "…"), ledger);

        assertThat(r.reason()).isNull();
        // The options stay, without the amount; a cost of time or of none is kept.
        assertThat(r.answer().options()).extracting(Option::costMn)
                .containsExactly(null, null, null, "Зардалгүй", "Ажлын 5 өдрийн дотор");
        assertThat(r.answer().options().get(0).labelMn()).isEqualTo("Гомдол гаргах");
        // The fine is shown where the service puts it.
        assertThat(r.answer().penalty()).isEqualTo(DRUNK);
    }

    @Test
    void aProvisionCitedTwiceIsShownOnce() {
        // On Ollama (README item 43): 14.7 part 5 twice in one answer.
        Citation noReason = new Citation("zorchil:14.7:p1", "zorchil", "14.7", null, "…", null);
        Citation again = new Citation("zorchil:14.7:p1", "zorchil", "14.7", null, "…", "Согтуугаар жолоодсон.");
        var r = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(noReason, cite("zorchil:14.7:p7"), again), "…"), ledger);

        assertThat(r.reason()).isNull();
        assertThat(r.answer().citations()).extracting(Citation::chunkId)
                .containsExactly("zorchil:14.7:p1", "zorchil:14.7:p7");
        // The first is kept, with the reason the second gave.
        assertThat(r.answer().citations().get(0).whyRelevant()).isEqualTo("Согтуугаар жолоодсон.");
    }

    @Test
    void aCountOfDaysIsSaidAsTheToolsCountIt() {
        // The appeal window is five working days; detention 7 to 30 calendar days.
        var f = AnswerValidator.Figures.of(ledger);
        assertThat(f.withDayBasis("Гомдлоо 5 хоногийн дотор гаргана.")).isEqualTo("Гомдлоо ажлын 5 өдрийн дотор гаргана.");
        assertThat(f.withDayBasis("5 хоногийн дотор гаргана.")).isEqualTo("Ажлын 5 өдрийн дотор гаргана.");
        assertThat(f.withDayBasis("Хугацаа: 5 хоног")).isEqualTo("Хугацаа: ажлын 5 өдөр");
        assertThat(f.withDayBasis("Гомдлоо 5 өдрийн дотор")).isEqualTo("Гомдлоо ажлын 5 өдрийн дотор");
        assertThat(f.withDayBasis("Шийдвэрээс хойш 5 хоногт")).isEqualTo("Шийдвэрээс хойш ажлын 5 өдөрт");
        // Said so already, either way round; calendar days as calendar days.
        assertThat(f.withDayBasis("ажлын 5 хоногийн дотор")).isEqualTo("ажлын 5 хоногийн дотор");
        assertThat(f.withDayBasis("5 ажлын өдөр")).isEqualTo("5 ажлын өдөр");
        assertThat(f.withDayBasis("7–30 хоног баривчилна")).isEqualTo("7–30 хоног баривчилна");
        // Calendar days said as working days lose "ажлын".
        assertThat(f.withDayBasis("ажлын 7 өдөр баривчилна")).isEqualTo("7 өдөр баривчилна");
        assertThat(f.withDayBasis("7 ажлын өдөр баривчилна")).isEqualTo("7 өдөр баривчилна");
        // Weeks, months and dates are not counts of days.
        assertThat(f.withDayBasis("1 жил, 12 сар, 2026 оны 5 сарын")).isEqualTo("1 жил, 12 сар, 2026 оны 5 сарын");

        // A number returned as both, or as neither, is left as written.
        var both = new ToolLedger(null);
        both.deadlines(List.of(APPEAL, deadline(51, "pay_fine", 5)));
        assertThat(AnswerValidator.Figures.of(both).withDayBasis("5 хоног")).isEqualTo("5 хоног");
        assertThat(f.withDayBasis("14 хоног")).isEqualTo("14 хоног");

        // The answer is served so.
        var r = AnswerValidator.validate(answer(null, List.of(), List.of(appealOption("5 хоног")),
                List.of(cite("zorchil:14.7:p1")), "Гомдлоо 5 хоногийн дотор гаргана."), ledger);
        assertThat(r.reason()).isNull();
        assertThat(r.answer().situationSummary()).isEqualTo("Гомдлоо ажлын 5 өдрийн дотор гаргана.");
        assertThat(r.answer().options().get(0).costMn()).isEqualTo("Ажлын 5 өдөр");
    }

    @Test
    void aDurationOfAnotherUnitIsRefused() {
        var months = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "Гомдлоо 5 сарын дотор гаргана."), ledger);
        assertThat(months.reason()).contains("5 сар");
        var inWords = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "Гомдлоо таван сарын дотор гаргана."), ledger);
        assertThat(inWords.reason()).contains("таван сарын");
        var weeks = AnswerValidator.validate(answer(null, List.of(), null,
                List.of(cite("zorchil:14.7:p1")), "Гомдлоо 5 долоо хоногийн дотор гаргана."), ledger);
        assertThat(weeks.reason()).contains("5 долоо хоног");

        // A year is twelve months, and a week seven days.
        var week = new ToolLedger(null);
        week.sawChunks(List.of("zorchil:14.7:p1"));
        week.deadlines(List.of(new Deadline(70L, "other", 1, "week", "calendar", null, null, "zorchil:14.7:p1")));
        week.penalty("zorchil", "14.7", "5", DRUNK, 1000);
        assertThat(AnswerValidator.validate(answer(null, List.of(), null, List.of(cite("zorchil:14.7:p1")),
                "1 долоо хоног буюу 7 хоногийн дотор; эрхийг 12 сар буюу 1 жилээр хасна."), week).reason()).isNull();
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
        var kept = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7", null,
                "«согтуурсан үедээ жолоодсон бол хүнийг дөрвөн зуун нэгжтэй»", "Согтуугаар жолоодсон тохиолдол.")), ledger);
        assertThat(kept.ok()).isTrue();
        assertThat(kept.answer().citations().get(0).quote())
                .isEqualTo("«согтуурсан үедээ жолоодсон бол хүнийг дөрвөн зуун нэгжтэй»");

        // Words left out with an ellipsis: both pieces are in the text.
        var elided = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7", null,
                "согтуурсан үедээ жолоодсон бол … жолоодох эрхийг нэг жилийн хугацаагаар хасна.", "…")), ledger);
        assertThat(elided.answer().citations().get(0).quote()).isNotNull();

        // The same two pieces the other way round are not what the provision
        // says: the provision's own opening is shown instead.
        var rearranged = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7", null,
                "жолоодох эрхийг нэг жилийн хугацаагаар хасна … согтуурсан үедээ жолоодсон бол", "…")), ledger);
        assertThat(rearranged.ok()).isTrue();
        assertThat(rearranged.answer().citations().get(0).quote()).isEqualTo(PART_7);

        // A paraphrase with a changed amount: served, but not as the law's wording.
        var paraphrase = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7", null,
                "согтуугаар жолоодсон бол хүнийг таван зуун нэгжээр торгоно", "…")), ledger);
        assertThat(paraphrase.ok()).isTrue();
        assertThat(paraphrase.answer().citations().get(0).quote()).isEqualTo(PART_7)
                .doesNotContain("таван зуун");

        // Too short to prove anything, or no quote at all (the model is no
        // longer asked for one): the opening. A chunk whose text no tool
        // returned: nothing.
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", "zorchil", "14.7", null, "бол", "…")),
                ledger).answer().citations().get(0).quote()).isEqualTo(PART_7);
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p7", null, null, null, null, "…")),
                ledger).answer().citations().get(0).quote()).isEqualTo(PART_7);
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7", null,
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

    // A sub-chunk of a long article: parts 1 to 6, with items under 5.
    static final String PARTS_1_TO_6 = "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих\n"
            + "1.Тээврийн хэрэгсэл жолоодох эрхгүй хүн тээврийн хэрэгсэл жолоодсон бол хүнийг дөрвөн зуун нэгжтэй "
            + "тэнцэх хэмжээний төгрөгөөр торгоно.\n"
            + "5.Жолооч:\n5.1.согтуурсан, мансуурсан үедээ тээврийн хэрэгсэл жолоодсон;\n"
            + "5.3.шалгуулахаас зайлсхийсэн бол дөрвөн зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.\n"
            + "6.Ядарсан үедээ тээврийн хэрэгсэл жолоодсон бол хүнийг хорин таван нэгжтэй тэнцэх хэмжээний "
            + "төгрөгөөр торгоно.";

    Citation recorded(String part) {
        return AnswerValidator.asRecorded(new Citation("zorchil:14.7:p1", null, null, part, null, "…"), ledger);
    }

    @Test
    void aCitationOfOnePartOfALongArticleShowsThatPartsWords() {
        ledger.sawChunk("zorchil:14.7:p1", PARTS_1_TO_6);
        // However the model writes the part.
        for (String named : List.of("6", "14.7.6", "6 дахь хэсэг")) {
            assertThat(recorded(named).part()).as(named).isEqualTo("6");
            assertThat(recorded(named).quote()).as(named).startsWith("6.Ядарсан үедээ");
        }
        // A part's own line, not its first item's; an item, its line.
        assertThat(recorded("5").quote()).startsWith("5.Жолооч:\n5.1.согтуурсан");
        assertThat(recorded("5.3").part()).isEqualTo("5.3");
        assertThat(recorded("5.3").quote()).startsWith("5.3.шалгуулахаас");
        // A part the text does not have is not shown: no part, the chunk's opening.
        assertThat(recorded("9").part()).isNull();
        assertThat(recorded("9").quote()).startsWith("1.Тээврийн хэрэгсэл");
        assertThat(recorded("51").part()).isNull();
        // None named: as before.
        assertThat(recorded(null).part()).isNull();
        assertThat(recorded(null).quote()).startsWith("1.Тээврийн хэрэгсэл");
        // The law and article still come from the id.
        assertThat(recorded("6").article()).isEqualTo("14.7");
    }

    @Test
    void aWhyRelevantThatCopiesTheProvisionIsDroppedAndALongOneIsCut() {
        ledger.sawChunk("zorchil:14.7:p1", PARTS_1_TO_6);
        // Part 6 copied out, as the 4B model did on the GPU. Its 25 units are
        // no tool's: in the copy they refused the answer. The copy is not
        // served; the law's words are, as the quote.
        String copy = "6.Ядарсан үедээ тээврийн хэрэгсэл жолоодсон бол хүнийг хорин таван нэгжтэй "
                + "тэнцэх хэмжээний төгрөгөөр торгоно.";
        var copied = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", null, null, "6", null, copy)), ledger);
        assertThat(copied.reason()).isNull();
        assertThat(copied.answer().citations().get(0).whyRelevant()).isNull();
        assertThat(copied.answer().citations().get(0).quote()).startsWith("6.Ядарсан үедээ");

        // Long, in the model's own words: cut at a word.
        String own = "Энэ заалт нь жолооч ядарсан үедээ жолоодсон тохиолдлыг зохицуулдаг бөгөөд ".repeat(4).strip();
        String cut = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", null, null, null, null, own)), ledger)
                .answer().citations().get(0).whyRelevant();
        assertThat(cut).endsWith("…").hasSizeLessThanOrEqualTo(AnswerValidator.WHY_CHARS + 1);
        assertThat(own).startsWith(cut.substring(0, cut.length() - 1));

        // Short: as written.
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", null, null, null, null,
                " Ядарсан үедээ жолоодсон тохиолдол. ")), ledger).answer().citations().get(0).whyRelevant())
                .isEqualTo("Ядарсан үедээ жолоодсон тохиолдол.");
    }

    @Test
    void theLawAndArticleOfACitationComeFromItsChunkId() {
        ledger.sawChunk("zorchil_shalgan:1.12:p2", "2.Шийтгэлд гомдол гаргана.");
        var r = AnswerValidator.validate(citing(new Citation("zorchil_shalgan:1.12:p2", "zorchil", "14.8", null,
                null, "Гомдол гаргах эрх.")), ledger);
        assertThat(r.ok()).isTrue();
        Citation served = r.answer().citations().get(0);
        assertThat(served.lawId()).isEqualTo("zorchil_shalgan");
        assertThat(served.article()).isEqualTo("1.12");
        assertThat(served.whyRelevant()).isEqualTo("Гомдол гаргах эрх.");
    }

    @Test
    void aFigureInWhyACitationIsRelevantIsCheckedLikeAnyProse() {
        var r = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7", null, null,
                "Энэ заалтаар 250 нэгжээр торгоно.")), ledger);
        assertThat(r.ok()).isFalse();
        assertThat(r.reason()).contains("250");
        // A figure a tool did return may be restated there.
        assertThat(AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7", null, null,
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

        var chinese = AnswerValidator.validate(citing(new Citation("zorchil:14.7:p1", "zorchil", "14.7", null, null,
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

    static final String ASKED = "Торгуулийн шийтгэлд гомдол гаргах хугацаа хэд вэ?";

    static AnswerContract written(String summary, List<String> steps, List<Option> options, String escalation) {
        return new AnswerContract(summary, steps, options, null, null, List.of(cite("zorchil:14.7:p1")),
                Confidence.HIGH, escalation, null);
    }

    @Test
    void theQuestionRestatedTheRulesCopiedAndRepeatsAreDropped() {
        // What the 4B wrote on the GPU (2026-12-24), less its citations.
        Option same = new Option("Гомдол гаргах боломжтой", "Гомдол гаргах боломжтой.", "…", null,
                List.of("zorchil:14.7:p1"));
        Option asked = new Option("Гомдол гаргах", "торгуулийн шийтгэлд гомдол гаргах хугацаа хэд вэ", "…", null,
                List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(written("Торгуулийн шийтгэлд гомдол гаргах хугацаа хэд вэ?",
                List.of("Хугацааг getDeadlines-аас авна.", "Торгуулийн шийтгэлд гомдол гаргах хугацаа хэд вэ?",
                        "Шийдвэрийг хүлээн авсан өдрөө тэмдэглэж аваарай.", "Шийдвэрийг хүлээн авсан өдрөө тэмдэглэж аваарай!"),
                List.of(same, asked, same), "INSUFFICIENT"), ledger, ASKED);

        assertThat(r.reason()).isNull();
        AnswerContract a = r.answer();
        assertThat(a.situationSummary()).as("the question word for word").isNull();
        assertThat(a.immediateSteps()).containsExactly("Шийдвэрийг хүлээн авсан өдрөө тэмдэглэж аваарай.");
        assertThat(a.options()).containsExactly(same);
        assertThat(a.escalation()).as("no Cyrillic letter").isNull();
        // What the tools returned is still shown: the appeal window.
        assertThat(a.deadlines()).containsExactly(APPEAL);
    }

    @Test
    void anAnswerWithNothingLeftButItsCitationsIsRefused() {
        ToolLedger searched = new ToolLedger(null);
        searched.sawChunks(List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(written("Торгуулийн шийтгэлд гомдол гаргах хугацаа хэд вэ?",
                List.of("Хууль зүйн аливаа мэдэгдлийг searchLaw эсвэл getArticle-аар олсон заалт дээр үндэслэнэ."),
                List.of(), "NO"), searched, ASKED);
        assertThat(r.reason()).isEqualTo("the answer only restates the question");

        // The model's own summary is an answer, even with nothing else.
        assertThat(AnswerValidator.validate(written("Шийдвэрийг хүлээн авснаас хойш гомдол гаргана.",
                List.of(), List.of(), null), searched, ASKED).reason()).isNull();
    }

    @Test
    void theModelsOwnWordsAreKeptAndWithoutTheQuestionOnlyRepeatsAndCopiesGo() {
        // A restatement in other words is what the summary is for (AnswerContract).
        var r = AnswerValidator.validate(written("Та торгуулийн шийдвэрийг эсэргүүцэх хугацааг асуусан байна.",
                List.of("Яаралтай бол 102 дугаарт залгана.", "SMS-ээр ирсэн мэдэгдлээ хадгална."),
                List.of(), "Эргэлзвэл цагдаагийн байгууллагад хандана уу."), ledger, ASKED);
        assertThat(r.reason()).isNull();
        assertThat(r.answer().situationSummary()).startsWith("Та торгуулийн");
        assertThat(r.answer().immediateSteps()).hasSize(2);
        assertThat(r.answer().escalation()).startsWith("Эргэлзвэл");

        var noQuestion = AnswerValidator.validate(written(ASKED, List.of("Хугацааг getDeadlines-аас авна."),
                List.of(), null), ledger);
        assertThat(noQuestion.answer().situationSummary()).isEqualTo(ASKED);
        assertThat(noQuestion.answer().immediateSteps()).isEmpty();
    }

    @Test
    void anAmountInTheCurrencysCodeOrInACostWithNoCurrencyIsRefused() {
        // Served on the GPU (2026-12-24) before МАН was read as money.
        Option invented = new Option("Эмнэлгийн тусламж", "Осолд өртсөн хүнд тусламж үзүүлнэ.",
                "Тооцоолсон хэмжээ: 1000000 МАН", null, List.of("zorchil:14.7:p1"));
        assertThat(AnswerValidator.validate(written("Осол гарсан үед хийх зүйл.", List.of(), List.of(invented), null),
                ledger, ASKED).reason()).isEqualTo("figure in text not returned by calculatePenalty: 1000000 МАН");
        assertThat(AnswerValidator.validate(written("Торгууль нь 70 200 MNT байна.", List.of(), List.of(), null),
                ledger, ASKED).reason()).startsWith("figure in text not returned by calculatePenalty");
        Option bare = new Option("Төлөх", "Торгуулиа төлнө.", "Нийт 250000", null, List.of("zorchil:14.7:p1"));
        assertThat(AnswerValidator.validate(written("Торгуулиа төлж болно.", List.of(), List.of(bare), null),
                ledger, ASKED).reason()).isEqualTo("figure in text not returned by calculatePenalty: 250000");
        // What calculatePenalty returned may be written so; "манай" is not МАН.
        Option fine = new Option("Төлөх", "Торгуулиа төлнө.", "400 000 төгрөг буюу 400000 MNT", null,
                List.of("zorchil:14.7:p1"));
        assertThat(AnswerValidator.validate(written("Манай 5 манай хуулиар торгоно.", List.of(), List.of(fine), null),
                ledger, ASKED).reason()).isNull();
    }

    @Test
    void anEscalationOfAWordOrTwoIsDropped() {
        var r = AnswerValidator.validate(written("Гомдол гаргах боломжтой.", List.of(), List.of(), "мэдэхгүй"),
                ledger, ASKED);
        assertThat(r.reason()).isNull();
        assertThat(r.answer().escalation()).isNull();
        assertThat(AnswerValidator.validate(written("Гомдол гаргах боломжтой.", List.of(), List.of(), "Mэдэхгүй"),
                ledger, ASKED).answer().escalation()).isNull();
    }

    @Test
    void anOptionLinkedToAnUnknownDeadlineLinksNone() {
        // Seen on the GPU: the options numbered 1, 2, 3 there, with no getDeadlines call.
        Option o = new Option("Гомдол", "…", "…", 999L, List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(answer(null, List.of(), List.of(o, appealOption("…")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).isNull();
        assertThat(r.answer().options()).extracting(Option::deadlineId).containsExactly(null, 41L);
        assertThat(r.answer().deadlines()).containsExactly(APPEAL);
    }

    @Test
    void aDurationNoToolReturnedIsRefusedThoughItsDeadlineLinkIsDropped() {
        Option o = new Option("Гомдол", "Гомдлоо 14 хоногийн дотор гаргана.", "…", 999L,
                List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(answer(null, List.of(), List.of(o),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).contains("14 хоног");
    }

    @Test
    void anOptionLinkedToDeadlineZeroLinksNone() {
        // Seen on the CPU model: 0 where it meant "no deadline". No deadline's id is below 1.
        Option zero = new Option("Торгуулиа төлөх", "…", "…", 0L, List.of("zorchil:14.7:p1"));
        var r = AnswerValidator.validate(answer(null, List.of(), List.of(zero, appealOption("…")),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger);
        assertThat(r.reason()).isNull();
        assertThat(r.answer().options()).extracting(Option::deadlineId).containsExactly(null, 41L);
        assertThat(r.answer().options().get(0).labelMn()).isEqualTo("Торгуулиа төлөх");

        Option negative = new Option("Гомдол", "…", "…", -1L, List.of("zorchil:14.7:p1"));
        assertThat(AnswerValidator.validate(answer(null, List.of(), List.of(negative),
                List.of(cite("zorchil:14.7:p1")), "…"), ledger).answer().options().get(0).deadlineId()).isNull();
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
