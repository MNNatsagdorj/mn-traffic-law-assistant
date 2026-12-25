package mn.police.assistant.retrieval;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LawWordsTest {

    @Test
    void anOffenceInEverydayWordsIsSearchedInTheLawsWords() {
        String drunkDriving = "Жолооч согтуурсан, мансуурсан үедээ тээврийн хэрэгсэл жолоодсон";
        // "машин" is in it already.
        assertThat(LawWords.of("Архи уучихаад машин жолоодоод цагдаад баригдвал яах вэ?")).isEqualTo(drunkDriving);
        assertThat(LawWords.of("Пиво уусны дараа жолоодвол")).isEqualTo(drunkDriving);
        assertThat(LawWords.of("Хар тамхи хэрэглээд жолоодвол")).isEqualTo(drunkDriving);
        assertThat(LawWords.of("Согтуугаар жолоо барьсан бол үнэмлэхийг хэдэн жилээр хасдаг вэ?"))
                .isEqualTo(drunkDriving + ", жолоодох эрх");
        assertThat(LawWords.of("Утсаар ярьж байгаад машинаа мөргөчихлөө"))
                .isEqualTo("тээврийн хэрэгсэл жолоодох үед хөдөлгөөнт утас хэрэглэсэн");
        assertThat(LawWords.of("Цагдаа үлээлгэхэд татгалзвал яах вэ?"))
                .isEqualTo("согтуурсан, мансуурсан эсэхийг зохих журмын дагуу шалгуулахаас зайлсхийсэн");
        assertThat(LawWords.of("Утсаа барьж яриад явж байхад цагдаа зогсоолоо."))
                .isEqualTo("тээврийн хэрэгсэл жолоодох үед хөдөлгөөнт утас хэрэглэсэн");
    }

    @Test
    void aContextWordAloneIsNoOffenceAndTheParticleIsNoDrink() {
        // Searched alone, "тээврийн хэрэгсэл" finds nothing in particular.
        assertThat(LawWords.of("Машинаа зогсоолд тавиад ирэхэд мөргөчихсөн байсан")).isNull();
        assertThat(LawWords.of("Жолооны үнэмлэх хэзээ дуусах вэ?")).isNull();
        // "уу", "үү" ask; "уусан" drank.
        assertThat(LawWords.of("Торгуулиа банкаар төлж болох уу? Зөв үү?")).isNull();
        assertThat(LawWords.of(null)).isNull();
    }
}
