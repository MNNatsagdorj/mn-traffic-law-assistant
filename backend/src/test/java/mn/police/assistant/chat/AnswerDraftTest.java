package mn.police.assistant.chat;

import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AnswerDraftTest {

    // What the tools "returned": 14.7 part 5, 400 units, a year's licence or
    // 7–30 days, and the 5-working-day appeal window.
    static final PenaltyRange DRUNK = new PenaltyRange(400, 400, 400_000L, 400_000L,
            true, 12, 12, 7, 30, "unknown", false);
    static final Deadline APPEAL = new Deadline(41L, "appeal", 5, "day", "working",
            "хүлээн авснаас хойш", null, "zorchil_shalgan:7.7");

    ToolLedger ledger;
    AnswerDraft draft;

    @BeforeEach
    void tools() {
        ledger = new ToolLedger(null);
        ledger.penalty("zorchil", "14.7", "5", DRUNK, 1000);
        ledger.deadlines(List.of(APPEAL));
        draft = new AnswerDraft(ledger);
    }

    /** Every draft shown while {@code json} is written in pieces of {@code piece} characters. */
    List<AnswerDraft.Draft> written(String json, int piece) {
        List<AnswerDraft.Draft> out = new ArrayList<>();
        for (int i = 0; i < json.length(); i += piece) {
            draft.append(json.substring(i, Math.min(json.length(), i + piece)));
            draft.next().ifPresent(out::add);
        }
        return out;
    }

    @Test
    void theProseIsShownAsItIsWrittenAWholeWordAtATime() {
        String json = "{\"situationSummary\":\"Та согтуугаар тээврийн хэрэгсэл жолоодсон гэж ойлголоо.\","
                + "\"immediateSteps\":[\"Тээврийн хэрэгсэл бүү жолоодоорой.\",\"Шийдвэрийг \\\"хүлээн\\\" аваарай.\"],"
                + "\"options\":[{\"labelMn\":\"Гомдол гаргах\",\"descriptionMn\":\"Шийдвэрийг эс зөвшөөрвөл гомдол гаргаж болно.\","
                + "\"costMn\":\"Зардалгүй\",\"deadlineId\":41,\"citationChunkIds\":[\"zorchil_shalgan:7.7\"]}],"
                + "\"citations\":[{\"chunkId\":\"zorchil:14.7:p5\"}],\"confidence\":\"MEDIUM\"}";
        List<AnswerDraft.Draft> drafts = written(json, 7);

        assertThat(drafts).hasSizeGreaterThan(5);
        // Each shown text is a whole word or more of what was written: never half a word.
        for (AnswerDraft.Draft d : drafts) {
            if (d.situationSummary() != null) {
                assertThat("Та согтуугаар тээврийн хэрэгсэл жолоодсон гэж ойлголоо.").startsWith(d.situationSummary());
                assertThat(d.situationSummary()).matches("(Та|.* \\S+|.*\\.)");
            }
        }
        AnswerDraft.Draft last = drafts.get(drafts.size() - 1);
        assertThat(last.situationSummary()).isEqualTo("Та согтуугаар тээврийн хэрэгсэл жолоодсон гэж ойлголоо.");
        // Escapes read as the text they stand for.
        assertThat(last.immediateSteps()).containsExactly("Тээврийн хэрэгсэл бүү жолоодоорой.", "Шийдвэрийг \"хүлээн\" аваарай.");
        assertThat(last.options()).containsExactly(new AnswerDraft.OptionDraft("Гомдол гаргах",
                "Шийдвэрийг эс зөвшөөрвөл гомдол гаргаж болно.", "Зардалгүй"));
        assertThat(draft.held()).isFalse();
    }

    @Test
    void aFigureIsShownOnlyOnceItsUnitIsWrittenAndAToolReturnedIt() {
        // The fine the tools returned: shown, once "нэгжтэй тэнцэх" says what 400 counts.
        draft.append("{\"situationSummary\":\"Торгууль 400");
        assertThat(draft.next()).map(AnswerDraft.Draft::situationSummary).contains("Торгууль");
        draft.append(" нэгжтэй");
        assertThat(draft.next()).isEmpty();
        draft.append(" тэнцэх хэмжээний");
        assertThat(draft.next()).map(AnswerDraft.Draft::situationSummary).contains("Торгууль 400 нэгжтэй тэнцэх");
        assertThat(draft.held()).isFalse();
    }

    @Test
    void aFigureNoToolReturnedIsNeverShownAndNothingMoreIs() {
        // As the 4B wrote on 2026-12-25: 400 тугрик for 400 units.
        draft.append("{\"situationSummary\":\"Согтуу жолоодвол 400");
        Optional<AnswerDraft.Draft> before = draft.next();
        assertThat(before).map(AnswerDraft.Draft::situationSummary).contains("Согтуу жолоодвол");
        draft.append(" төгрөгөөр торгоно. Мөн");
        assertThat(draft.next()).isEmpty();
        assertThat(draft.held()).isTrue();
        draft.append(" эрхийг хасна.\",\"immediateSteps\":[\"Бүү жолоодоорой.\"]}");
        assertThat(draft.next()).isEmpty();
    }

    @Test
    void aFigureWrittenOutIsHeldAsDigitsAre() {
        draft.append("{\"situationSummary\":\"Жолоодох эрхийг нэг жилээр хасаж, дөрвөн зуун");
        assertThat(draft.next()).map(AnswerDraft.Draft::situationSummary).contains("Жолоодох эрхийг нэг жилээр хасаж,");
        draft.append(" нэгжтэй тэнцэх хэмжээгээр, эсхүл долоогоос гуч хоногоор баривчилна.\"");
        assertThat(draft.next()).map(AnswerDraft.Draft::situationSummary)
                .contains("Жолоодох эрхийг нэг жилээр хасаж, дөрвөн зуун нэгжтэй тэнцэх хэмжээгээр, эсхүл долоогоос гуч хоногоор баривчилна.");
        // A duration no tool returned, written out.
        draft.append(",\"immediateSteps\":[\"Арван хоногийн дотор төлнө.\"]");
        assertThat(draft.next()).isEmpty();
        assertThat(draft.held()).isTrue();
    }

    @Test
    void aLargeNumberInACostIsAnAmountWhateverFollowsIt() {
        draft.append("{\"options\":[{\"labelMn\":\"Төлөх\",\"costMn\":\"1000000 МАН\"}]}");
        assertThat(draft.next()).isEmpty();
        assertThat(draft.held()).isTrue();
    }

    @Test
    void whatTheValidatorRepairsIsShownRepaired() {
        // Five working days written as "5 хоног"; the fine written as an option's cost.
        draft.append("{\"situationSummary\":\"Гомдлоо 5 хоногийн дотор гаргана.\","
                + "\"options\":[{\"labelMn\":\"Гомдол гаргах\",\"costMn\":\"400,000 төгрөг\"},"
                + "{\"labelMn\":\"Төлөх\",\"costMn\":\"Зардалгүй\"}]}");
        AnswerDraft.Draft d = draft.next().orElseThrow();
        assertThat(d.situationSummary()).isEqualTo("Гомдлоо ажлын 5 өдрийн дотор гаргана.");
        assertThat(d.options()).containsExactly(new AnswerDraft.OptionDraft("Гомдол гаргах", null, null),
                new AnswerDraft.OptionDraft("Төлөх", null, "Зардалгүй"));
        // Not held: the answer is served without the cost.
        assertThat(draft.held()).isFalse();
    }

    @Test
    void aReasoningBlockAndProseBeforeTheObjectAreNotTheAnswer() {
        draft.append("<think>\nТоргууль 999 төгрөг гэж бодож байна");
        assertThat(draft.next()).isEmpty();
        draft.append("\n</think>\n\nХариулт: {\"situationSummary\":\"Та асуусан. Дараа");
        assertThat(draft.next()).map(AnswerDraft.Draft::situationSummary).contains("Та асуусан.");
        assertThat(draft.held()).isFalse();
    }

    @Test
    void aNewRoundStartsAgain() {
        draft.append("{\"situationSummary\":\"Эхний оролдлого 999 төгрөг гэж бол");
        assertThat(draft.next()).isEmpty();
        assertThat(draft.held()).isTrue();
        // What held the first round is not the answer either.
        draft.restart();
        assertThat(draft.held()).isFalse();
        draft.append("{\"situationSummary\":\"Хоёр дахь удаагийн хариулт энд");
        assertThat(draft.raw()).startsWith("{\"situationSummary\":\"Хоёр");
        assertThat(draft.next()).map(AnswerDraft.Draft::situationSummary).contains("Хоёр дахь удаагийн хариулт");
    }

    @Test
    void whatIsSettledIsWhatTheModelHasFinishedWriting() {
        draft.append("{\"situationSummary\":\"Та согтуугаар жолоодсон.\",\"immediateSteps\":[\"Бүү жолоодоорой.\",\"Шийдвэрээ ав");
        AnswerContract s = draft.settled();
        assertThat(s.situationSummary()).isEqualTo("Та согтуугаар жолоодсон.");
        assertThat(s.immediateSteps()).containsExactly("Бүү жолоодоорой.");

        draft.append("на.\"],\"options\":[{\"labelMn\":\"Төлөх\",\"descriptionMn\":\"Торгуулиа төлнө.\",\"costMn\":\"0 төгрөг\"}");
        assertThat(draft.settled().immediateSteps()).containsExactly("Бүү жолоодоорой.", "Шийдвэрээ авна.");
        // An option may still go on until the model is past it.
        assertThat(draft.settled().options()).isEmpty();
        draft.append(",{\"labelMn\":\"Гомдол");
        assertThat(draft.settled().options()).extracting(AnswerContract.Option::costMn).containsExactly("0 төгрөг");
        draft.append(" гаргах\",\"costMn\":null}],\"citations\":[");
        assertThat(draft.settled().options()).extracting(AnswerContract.Option::labelMn)
                .containsExactly("Төлөх", "Гомдол гаргах");
    }

    @Test
    void theTextBeforeAFigureAtItsEndIsWhatIsShown() {
        assertThat(AnswerDraft.withoutTrailingFigure("Торгууль нь 400")).isEqualTo("Торгууль нь");
        assertThat(AnswerDraft.withoutTrailingFigure("Торгууль нь 400 нэгж")).isEqualTo("Торгууль нь");
        assertThat(AnswerDraft.withoutTrailingFigure("Торгууль нь 400 нэгжтэй тэнцэх")).isEqualTo("Торгууль нь 400 нэгжтэй тэнцэх");
        assertThat(AnswerDraft.withoutTrailingFigure("ажлын 5 өдөр")).isEqualTo("ажлын");
        assertThat(AnswerDraft.withoutTrailingFigure("эсхүл долоогоос гуч")).isEqualTo("эсхүл");
        assertThat(AnswerDraft.withoutTrailingFigure("Тоо алга")).isEqualTo("Тоо алга");
        assertThat(AnswerDraft.toLastWord("Нэг хоёр гурв")).isEqualTo("Нэг хоёр");
        assertThat(AnswerDraft.toLastWord("Нэг")).isEmpty();
    }
}
