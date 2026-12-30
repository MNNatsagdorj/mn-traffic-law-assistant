package mn.police.assistant.tools;

import mn.police.assistant.chat.ToolLedger;
import mn.police.assistant.retrieval.Chunk;
import mn.police.assistant.retrieval.HybridRetriever;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LawToolsTest {

    @Test
    void partIsNormalisedToThePrintedNumber() {
        assertThat(LawTools.normalizePart("14.7", null)).isNull();
        assertThat(LawTools.normalizePart("14.7", " ")).isNull();
        assertThat(LawTools.normalizePart("14.7", "5")).isEqualTo("5");
        assertThat(LawTools.normalizePart("14.7", "5.")).isEqualTo("5");
        assertThat(LawTools.normalizePart("14.7", "5.3")).isEqualTo("5.3");
        assertThat(LawTools.normalizePart("14.7", "14.7.5")).isEqualTo("5");
        assertThat(LawTools.normalizePart("14.7", "5 дахь хэсэг")).isEqualTo("5");
        assertThat(LawTools.normalizePart("12¹", "12^1.2")).isEqualTo("2");
        // Garbage matches nothing rather than widening to the whole article.
        assertThat(LawTools.normalizePart("14.7", "тав")).isEmpty();
    }

    @Test
    void theModelIsShownTheLawWithItsAmountsHiddenThePageAndTheQuotesAsItIs() {
        String part23 = "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих\n"
                + "23.Жолооч гэрлэн, эсхүл зохицуулагчийн дохиог зөрчин замын хөдөлгөөнд оролцсон бол хүнийг"
                + " хорин нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.";
        var chunk = new Chunk("zorchil:14.7:p23", "zorchil", "14.7", "23",
                "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих", part23, null, 0);
        var retriever = mock(HybridRetriever.class);
        when(retriever.search(anyString(), any(), anyInt())).thenReturn(List.of(chunk));
        when(retriever.getArticle("zorchil", "14.7")).thenReturn(List.of(chunk));
        var tools = new LawTools(retriever, null, true, false, 5, 700, 0);
        var ledger = new ToolLedger(null);
        var context = new ToolContext(Map.of(ToolLedger.KEY, ledger));

        String hidden = part23.replace("хорин нэгжтэй", "… нэгжтэй");
        assertThat(tools.searchLaw("Улаан гэрлээр гарвал", null, context)).extracting(LawTools.SearchHit::text)
                .containsExactly(hidden);
        assertThat(tools.getArticle("zorchil", "14.7", context)).extracting(LawTools.SearchHit::text)
                .containsExactly(hidden);
        // The page's, and what a citation's quote is served from.
        assertThat(tools.search("Улаан гэрлээр гарвал", null, context)).extracting(LawTools.SearchHit::text)
                .containsExactly(part23);
        assertThat(ledger.chunkText("zorchil:14.7:p23")).contains(part23);
        // Cited by the parts shown, as before.
        assertThat(tools.searchLaw("Улаан гэрлээр гарвал", null, context).get(0).citation())
                .isEqualTo(tools.search("Улаан гэрлээр гарвал", null, context).get(0).citation());
    }

    static LawTools.SearchHit hit(String id, int chars) {
        return new LawTools.SearchHit(id, "zorchil", "14.7", "Зөрчлийн тухай хууль, 14.7", "а".repeat(chars), 2025);
    }

    @Test
    void anArticleIsHandedBackWithinItsBudget() {
        var three = List.of(hit("zorchil:14.7:1", 1000), hit("zorchil:14.7:2", 1500), hit("zorchil:14.7:3", 900));

        // No budget: the whole article, as before.
        assertThat(LawTools.withinBudget(three, 0)).isSameAs(three);
        // In order until the budget: the chunk that crosses it is cut, the rest left out.
        var cut = LawTools.withinBudget(three, 2000);
        assertThat(cut).extracting(LawTools.SearchHit::chunkId).containsExactly("zorchil:14.7:1", "zorchil:14.7:2");
        assertThat(cut.get(1).text()).hasSize(1000 + 1).endsWith("…");
        // Too little left to be worth starting: the next chunk is not cut to a stub.
        assertThat(LawTools.withinBudget(three, 1100)).extracting(LawTools.SearchHit::chunkId)
                .containsExactly("zorchil:14.7:1");
        // A first chunk longer than the budget still comes back, cut.
        var first = LawTools.withinBudget(List.of(hit("zorchil:14.7:1", 5000)), 3000);
        assertThat(first).singleElement().satisfies(h -> assertThat(h.text()).hasSize(3001));
        // Everything fits: all of it, untouched.
        assertThat(LawTools.withinBudget(three, 10_000)).isEqualTo(three);
    }

    /** The shape of Зөрчлийн тухай хууль 14.7:p1 since part 3 was repealed, each part padded to length. */
    static final String HEAD = "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих\n";
    static final String P1 = "1.Тээврийн хэрэгсэл жолоодох эрхгүй хүн тээврийн хэрэгсэл жолоодсон бол торгоно."
            + " Энэ хэсэгт хамаарах бусад нөхцөл.".repeat(4) + "\n";
    static final String P2 = "2.Эрхгүй хүнд тээврийн хэрэгслийн жолоог шилжүүлсэн бол торгоно."
            + " Энэ хэсэгт хамаарах бусад нөхцөл.".repeat(4) + "\n";
    static final String P5 = "5.Жолооч:\n5.1.согтуурсан, мансуурсан үедээ тээврийн хэрэгсэл жолоодсон;\n"
            + "5.3.согтуурсан эсэхийг шалгуулахаас зайлсхийсэн бол эрхийг нэг жилийн хугацаагаар хасаж"
            + " торгох, эсхүл баривчлах шийтгэл оногдуулна.\n";
    static final String P6 = "6.Өвчтэй, эсхүл ядарсан үедээ тээврийн хэрэгсэл жолоодсон бол торгоно."
            + " Энэ хэсэгт хамаарах бусад нөхцөл.".repeat(4);
    static final String TEXT = HEAD + P1 + P2 + P5 + P6;

    @Test
    void aLongHitShowsThePartsThatShareTheQuestionsWords() {
        assertThat(TEXT.length()).isGreaterThan(700);
        String shown = LawTools.excerpt(TEXT, "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?", 400);
        // Part 5 holds "согт" and "шийт", which no other part does; "жоло" is in every part.
        assertThat(shown).isEqualTo(HEAD + LawTools.GAP + P5 + LawTools.GAP.strip());
        assertThat(shown.length()).isLessThanOrEqualTo(400);
        // Room for more: the next best fill it, in the order they are printed.
        String more = LawTools.excerpt(TEXT, "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?", 600);
        assertThat(more).startsWith(HEAD + P1).contains(P5).doesNotContain(P2.strip()).doesNotContain(P6);
        // Endings differ, the stem is the same: хасах, хасаж.
        assertThat(LawTools.excerpt(TEXT, "Эрхийг хэдэн жил хасах вэ?", 400)).contains(P5);
    }

    @Test
    void aHitIsShownFromItsOpeningWhenNoPartSharesAWordOrItFits() {
        // No word of the query in any part: the opening, as before.
        assertThat(LawTools.excerpt(TEXT, "Гэрлэлт цуцлуулах", 300)).isEqualTo(LawTools.cut(TEXT, 300));
        // Only words too short to match, or none.
        assertThat(LawTools.excerpt(TEXT, "юу вэ?", 300)).isEqualTo(LawTools.cut(TEXT, 300));
        // Short enough: all of it.
        assertThat(LawTools.excerpt(TEXT, "согтуу", TEXT.length())).isEqualTo(TEXT);
        // No parts to choose from.
        String plain = "а".repeat(900);
        assertThat(LawTools.excerpt(plain, "согтуу", 300)).isEqualTo(LawTools.cut(plain, 300));
        // A best part longer than the limit is still shown, cut.
        assertThat(LawTools.excerpt(TEXT, "согтуу", 200)).hasSize(201).startsWith(HEAD + LawTools.GAP + "5.Жолооч:");
    }

    @Test
    void anExcerptIsCitedByThePartsItShows() {
        var p1 = new Chunk("zorchil:14.7:p1", "zorchil", "14.7", "1",
                HEAD.strip(), TEXT, null, 0);
        String shown = LawTools.excerpt(TEXT, "Согтуу жолоодсон бол ямар шийтгэл вэ?", 400);
        assertThat(p1.citationOf(shown)).isEqualTo("14.7 дугаар зүйлийн 5 дахь хэсэг");
    }

    @Test
    void theBudgetIsCheckedAtStart() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new LawTools(null, null, true, false, 0, 1200, 0))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new LawTools(null, null, true, false, 8, 1200, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aggregateKeepsTheLicenceBoundHonest() {
        var fixed = new PenaltyRepository.Row(400, true, 12, 12, 7, 30, false);
        var upTo = new PenaltyRepository.Row(500, true, null, 24, null, null, true);
        var plain = new PenaltyRepository.Row(50, false, null, null, null, null, true);

        var one = LawTools.aggregate(List.of(fixed), 1000, "unknown");
        assertThat(one.mntMin()).isEqualTo(400_000L);
        assertThat(one.licenceDeprived()).isTrue();
        assertThat(one.licenceMonthsMin()).isEqualTo(12);
        assertThat(one.licenceMonthsMax()).isEqualTo(12);
        assertThat(one.detentionDaysMin()).isEqualTo(7);
        assertThat(one.detentionDaysMax()).isEqualTo(30);

        // "up to 24 months" has no lower bound, so the combined one is unknown.
        var mixed = LawTools.aggregate(List.of(fixed, upTo, plain), 1000, "individual");
        assertThat(mixed.unitsMin()).isEqualTo(50);
        assertThat(mixed.unitsMax()).isEqualTo(500);
        assertThat(mixed.licenceMonthsMin()).isNull();
        assertThat(mixed.licenceMonthsMax()).isEqualTo(24);
        assertThat(mixed.verified()).isFalse();

        var none = LawTools.aggregate(List.of(plain), 1000, "individual");
        assertThat(none.licenceDeprived()).isFalse();
        assertThat(none.detentionDaysMax()).isNull();
        assertThat(none.verified()).isTrue();
    }
}
