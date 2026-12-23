package mn.police.assistant.chat;

import mn.police.assistant.chat.NumberWords.Figure;
import mn.police.assistant.chat.NumberWords.Kind;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NumberWordsTest {

    static long value(String words) {
        return NumberWords.value(List.of(words.split(" ")));
    }

    @Test
    void spellsOutTheAmountsTheLawUses() {
        assertThat(value("арван таван")).isEqualTo(15);
        assertThat(value("хорин")).isEqualTo(20);
        assertThat(value("нэг зуун тавин")).isEqualTo(150);
        assertThat(value("дөрвөн зуун")).isEqualTo(400);
        assertThat(value("нэг мянга таван зуун")).isEqualTo(1_500);
        assertThat(value("хорин мянган")).isEqualTo(20_000);
        assertThat(value("дөрвөн зуун мянган")).isEqualTo(400_000);
        assertThat(value("нэг сая хоёр зуун мянган")).isEqualTo(1_200_000);
    }

    @Test
    void readsAFigureOnlyDirectlyBeforeItsUnit() {
        assertThat(NumberWords.figures("хүнийг хорин нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно"))
                .containsExactly(new Figure(Kind.UNITS, 20, "хорин нэгжтэй"));
        assertThat(NumberWords.figures("Дөрвөн зуун мянган төгрөг төлнө."))
                .containsExactly(new Figure(Kind.MONEY, 400_000, "дөрвөн зуун мянган төгрөг"));
        // A full stop between them: the number belongs to the sentence before.
        assertThat(NumberWords.figures("Зорчигч хоёр. Хоног өнгөрсөн.")).isEmpty();
        assertThat(NumberWords.figures("нэг талаас, хоёр жолооч, гурван нэгжлэг, таван сарлаг")).isEmpty();
    }

    @Test
    void readsDurationsWithWorkingDaysWeeksAndRanges() {
        assertThat(NumberWords.figures("ажлын таван өдрийн дотор"))
                .containsExactly(new Figure(Kind.DURATION, 5, "таван өдрийн"));
        assertThat(NumberWords.figures("таван ажлын өдөр"))
                .containsExactly(new Figure(Kind.DURATION, 5, "таван ажлын өдөр"));
        assertThat(NumberWords.figures("нэг жилийн хугацаагаар"))
                .containsExactly(new Figure(Kind.DURATION, 1, "нэг жилийн"));
        assertThat(NumberWords.figures("зургаан сараас хоёр жил хүртэл"))
                .containsExactly(new Figure(Kind.DURATION, 6, "зургаан сараас"),
                        new Figure(Kind.DURATION, 2, "хоёр жил"));
        assertThat(NumberWords.figures("долоогоос гуч хоногийн хугацаагаар"))
                .containsExactly(new Figure(Kind.DURATION, 30, "гуч хоногийн"),
                        new Figure(Kind.DURATION, 7, "долоогоос гуч хоногийн"));
        assertThat(NumberWords.figures("долоо хоногийн дотор"))
                .containsExactly(new Figure(Kind.DURATION, 7, "долоо хоногийн"));
        assertThat(NumberWords.figures("хоёр долоо хоног"))
                .containsExactly(new Figure(Kind.DURATION, 2, "хоёр долоо хоног"));
        assertThat(NumberWords.figures("арван долоо хоног"))
                .containsExactly(new Figure(Kind.DURATION, 17, "арван долоо хоног"));
    }

    @Test
    void aDateInWordsIsNotADuration() {
        assertThat(NumberWords.figures("2026 оны арван нэгэн сарын нэгнээс")).isEmpty();
    }
}
