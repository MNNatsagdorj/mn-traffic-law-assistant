package mn.police.assistant.faq;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The licence categories and numbers a question and a reviewed answer's wording must share. */
class FaqServiceTest {

    @Test
    void aCategoryIsOneLetterInEitherScriptOrACodeTheLawUses() {
        assertThat(FaqService.codes("Б ангиллын үнэмлэхтэй хүн")).containsExactly("B");
        assertThat(FaqService.codes("B ангилалтай жолооч")).containsExactly("B");
        assertThat(FaqService.codes("в ангиллын")).as("В typed for B").containsExactly("B");
        assertThat(FaqService.codes("“C1” дэд ангилал болон “BE”")).containsExactly("BE", "C1");
        assertThat(FaqService.codes("С ангилал")).as("Cyrillic С").containsExactly("C");
        assertThat(FaqService.codes("Д ангиллын")).containsExactly("D");
    }

    @Test
    void numbersCountAndQuestionWordsDoNot() {
        assertThat(FaqService.codes("2 дахь удаагаа 14.7 дугаар зүйл")).containsExactly("14", "2", "7");
        assertThat(FaqService.codes("Согтуу жолоодвол ямар шийтгэл хүлээх вэ?")).isEmpty();
        assertThat(FaqService.codes("Юу жолоодож болох бэ")).as("бэ ends a question").isEmpty();
        assertThat(FaqService.codes("Би машин унасан")).isEmpty();
        assertThat(FaqService.codes(null)).isEmpty();
    }
}
