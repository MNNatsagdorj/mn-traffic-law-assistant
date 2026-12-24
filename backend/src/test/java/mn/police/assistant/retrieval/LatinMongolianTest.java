package mn.police.assistant.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LatinMongolianTest {

    static final LatinMongolian.Vocabulary NONE = new LatinMongolian.Vocabulary(Set.of());

    static String read(String latin) { return LatinMongolian.word(latin, NONE); }

    static String read(String latin, String... law) {
        return LatinMongolian.word(latin, new LatinMongolian.Vocabulary(List.of(law)));
    }

    @Test
    void onlyTextMostlyInLatinLettersIsRead() {
        assertThat(LatinMongolian.isLatin("zam deer osol garval yu hiih ve?")).isTrue();
        assertThat(LatinMongolian.isLatin("Зам дээр осол гарвал юу хийх вэ?")).isFalse();
        // A category letter in a Cyrillic question is not a Latin question.
        assertThat(LatinMongolian.isLatin("C ангиллын үнэмлэх")).isFalse();
        assertThat(LatinMongolian.isLatin("ok")).isFalse();
        assertThat(LatinMongolian.isLatin(null)).isFalse();
    }

    @Test
    void theLikeliestSpellingWhenTheLawDoesNotSay() {
        // Pairs of letters for one sound.
        assertThat(read("shiitgel")).isEqualTo("шийтгэл");
        assertThat(read("yostoi")).isEqualTo("ёстой");
        assertThat(read("hugatsaa")).isEqualTo("хугацаа");
        // а makes a word back-voweled, э front-voweled: у or ү, ы or ий.
        assertThat(read("zamiin")).isEqualTo("замын");
        assertThat(read("teevriin")).isEqualTo("тээврийн");
        assertThat(read("busee")).isEqualTo("бүсээ");
        // й after a vowel, ь at the end after a consonant.
        assertThat(read("baina")).isEqualTo("байна");
        assertThat(read("torguuli")).isEqualTo("торгууль");
        // "v" is в beside a vowel and ү between consonants.
        assertThat(read("avah")).isEqualTo("авах");
        assertThat(read("hvn")).isEqualTo("хүн");
        // The negative ending is -гүй whatever the word's vowels.
        assertThat(read("zogsohgui")).isEqualTo("зогсохгүй");
        // "yu" alone is юу, what; "y" opening a word before a consonant is я.
        assertThat(read("yu")).isEqualTo("юу");
        assertThat(read("ymar")).isEqualTo("ямар");
    }

    @Test
    void theLawsOwnWordsDecideWhatTheLettersCannot() {
        assertThat(read("hun")).isEqualTo("хун");
        assertThat(read("hun", "хүн", "хүний")).isEqualTo("хүн");
        assertThat(read("tuluh", "төлөх")).isEqualTo("төлөх");
        assertThat(read("hiih", "хийх")).isEqualTo("хийх");
        assertThat(read("tugrug", "төгрөг")).isEqualTo("төгрөг");
        assertThat(read("martsan", "мартсан")).isEqualTo("мартсан");
        assertThat(read("yarij", "ярьж")).isEqualTo("ярьж");
        // Not a word of the law, but it begins like one: the likeliest of those.
        assertThat(read("angilaliin", "ангилал", "ангиллын")).isEqualTo("ангилалын");
    }

    @Test
    void aQuestionsOwnWordsAreNotReadAsTheLawsWords() {
        // үе, a period of time, is a word of the law; the question's вэ is not.
        assertThat(read("ve", "үе")).isEqualTo("вэ");
        assertThat(read("yah", "ях")).isEqualTo("яах");
        assertThat(read("be")).isEqualTo("бэ");
    }

    @Test
    void aSentenceKeepsWhatIsNotLatinAndALoadFailureIsTriedAgain() {
        ChunkRepository chunks = mock(ChunkRepository.class);
        when(chunks.words())
                .thenThrow(new IllegalStateException("database down"))
                .thenReturn(List.of("Хүн", "хүний", "явган"));
        LatinMongolian latin = new LatinMongolian(chunks);

        // Read without the law's words, then with them. The text starts with
        // a capital, and a word typed with one keeps it.
        assertThat(latin.toCyrillic("2 dahi hun!")).isEqualTo("2 Дахь хун!");
        assertThat(latin.toCyrillic("yavgan hun 3.5 deer?")).isEqualTo("Явган хүн 3.5 дээр?");
        assertThat(latin.toCyrillic("hun ba Yavgan")).isEqualTo("Хүн ба Явган");
        verify(chunks, times(2)).words();

        assertThat(latin.toCyrillic("Явган хүн hun")).isEqualTo("Явган хүн hun");
    }
}
