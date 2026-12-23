package mn.police.assistant.law;

import mn.police.assistant.law.LawBooks.FinePart;
import mn.police.assistant.law.LawBooks.RuleBook;
import mn.police.assistant.law.ProvisionRepository.Provision;
import mn.police.assistant.tools.PenaltyRepository.Listed;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** How the stored chunks are put back into the rules and the list of fines. */
class LawBooksTest {

    static final String H147 = "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих";

    static Provision fine(String part, String text) {
        return new Provision("14.7", part, "Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих", H147,
                H147 + "\n" + text);
    }

    static Listed row(String part, String subject, int units) {
        return new Listed(part, subject, units, false, null, null, null, null, false, false);
    }

    @Test
    void numbersSortAsNumbers() {
        List<String> keys = new ArrayList<>(List.of("2.1", "1.10", "1.2", "", "1.2.11", "1.2.3", "10.1", "1"));
        keys.sort(LawBooks.NUMBERED);
        assertThat(keys).containsExactly("", "1", "1.2", "1.2.3", "1.2.11", "1.10", "2.1", "10.1");
    }

    @Test
    void theRulesComeBackChapterByChapterInTheirOwnOrderWithoutTheRepeatedHeading() {
        String ch1 = "Нэг. Нийтлэг үндэслэл";
        String ch10 = "Арав. Хөдөлгөөн эхлэх болон чиг өөрчлөх";
        RuleBook book = LawBooks.rules("durem", List.of(
                new Provision("10.2", null, ch10, ch10 + " > 10.2", "10.2. Жолооч ..."),
                new Provision("1.2", "1.2.11", ch1, ch1 + " > 1.2", ch1 + " > 1.2\n1.2.11. “давуу эрх” ..."),
                new Provision("1.1", null, ch1, ch1 + " > 1.1", "1.1. Энэ дүрмийн зорилго ..."),
                new Provision("1.2", "1.2", ch1, ch1 + " > 1.2", ch1 + " > 1.2\n1.2. Энэ дүрэмд ...\n1.2.1. “автобус” ..."),
                new Provision("10.10", null, ch10, ch10 + " > 10.10", "10.10. ...")));

        assertThat(book.chapters()).extracting(LawBooks.Chapter::heading).containsExactly(ch1, ch10);
        assertThat(book.chapters().get(0).clauses()).extracting(LawBooks.Clause::article).containsExactly("1.1", "1.2");
        assertThat(book.chapters().get(1).clauses()).extracting(LawBooks.Clause::article).containsExactly("10.2", "10.10");
        // The two chunks of 1.2 are one clause again, in order, and the heading line is gone.
        assertThat(book.chapters().get(0).clauses().get(1).text())
                .isEqualTo("1.2. Энэ дүрэмд ...\n1.2.1. “автобус” ...\n1.2.11. “давуу эрх” ...");
    }

    @Test
    void anArticleSplitsIntoItsPartsWithTheirItems() {
        List<LawBooks.PartText> parts = LawBooks.partTexts(List.of(
                fine("7", "7.Тээврийн хэрэгслийн ... торгоно."),
                fine("1", "1.Согтуурсан ...\n2.Жолоочийн:\n2.1.хөдөлмөр ...;\n2.2.ажил үүрэг ... торгоно.\n"
                        + "/Энэ хэсгийг 2023 оны ... хуулиар нэмсэн/\n"
                        // a letter read as a digit in the stored text: this is part 3, "3.Зам ..."
                        + "3.3ам дээр ... торгоно.")));
        assertThat(parts).extracting(LawBooks.PartText::number).containsExactly("1", "2", "3", "7");
        assertThat(parts.get(1).text()).isEqualTo(
                "2.Жолоочийн:\n2.1.хөдөлмөр ...;\n2.2.ажил үүрэг ... торгоно.\n/Энэ хэсгийг 2023 оны ... хуулиар нэмсэн/");
        assertThat(parts.get(2).text()).startsWith("3.3ам");
    }

    @Test
    void aSmallerNumberAtTheStartOfALineStaysInItsPart() {
        List<LawBooks.PartText> parts = LawBooks.partTexts(List.of(
                fine("1", "1.Нэг ...\n2.Хоёр ...\n1.Дахин гарсан мөр")));
        assertThat(parts).extracting(LawBooks.PartText::number).containsExactly("1", "2");
        assertThat(parts.get(1).text()).isEqualTo("2.Хоёр ...\n1.Дахин гарсан мөр");
    }

    @Test
    void everySanctionGoesToItsPartPricedInTheUnit() {
        List<FinePart> parts = LawBooks.parts(
                List.of(fine("1", "1.Нэг ... торгоно.\n2.Хоёр:\n2.1.... ;\n2.2.... торгоно.\n3.Гурав ...")),
                List.of(row("2.2", "legal_entity", 200), row("1", "individual", 20), row("2.2", "individual", 20),
                        // stated in a part the stored text does not have
                        row("9", "individual", 50)),
                1000);
        assertThat(parts).extracting(FinePart::part).containsExactly("1", "2", "3", "9");
        assertThat(parts.get(1).sanctions()).extracting(LawBooks.Sanction::subject)
                .containsExactly("individual", "legal_entity");
        assertThat(parts.get(1).sanctions()).extracting(LawBooks.Sanction::mnt).containsExactly(20_000L, 200_000L);
        assertThat(parts.get(1).sanctions().get(0).part()).isEqualTo("2.2");
        // A part with no sanction is still listed with its text; a sanction with no text is still listed.
        assertThat(parts.get(2).sanctions()).isEmpty();
        assertThat(parts.get(3).text()).isNull();
        assertThat(parts.get(3).sanctions()).hasSize(1);
    }

    @Test
    void anArticleStoredWholeKeepsItsFirstLine() {
        Provision whole = new Provision("14.4", null, "Авто замын тухай хууль зөрчих",
                "14.4 дүгээр зүйл. Авто замын тухай хууль зөрчих", "1.Авто зам ... торгоно.\n2.Хоёр ...");
        assertThat(LawBooks.body(whole)).startsWith("1.Авто зам");
        assertThat(LawBooks.title(List.of(whole))).isEqualTo("14.4 дүгээр зүйл. Авто замын тухай хууль зөрчих");
    }
}
