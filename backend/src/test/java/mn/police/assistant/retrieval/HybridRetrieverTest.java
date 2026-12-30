package mn.police.assistant.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HybridRetrieverTest {

    static Chunk chunk(String id) {
        return new Chunk(id, "zorchil", "14.7", null, "14.7 дугаар зүйл. Х", "t", null, 0);
    }

    @Test
    void superscriptSpellingsNormalise() {
        assertThat(HybridRetriever.normalizeArticle("12^1")).isEqualTo("12¹");
        assertThat(HybridRetriever.normalizeArticle("12-1")).isEqualTo("12¹");
        assertThat(HybridRetriever.normalizeArticle(" 14.7 ")).isEqualTo("14.7");
        // 12.1 is part 1 of article 12, not article 12¹.
        assertThat(HybridRetriever.normalizeArticle("12.1")).isEqualTo("12.1");
    }

    @Test
    void rrfRewardsAgreementBetweenArms() {
        var a = chunk("a");
        var b = chunk("b");
        var c = chunk("c");
        List<Chunk> fused = HybridRetriever.fuse(List.of(List.of(a, b), List.of(b, c)), 3);
        assertThat(fused).extracting(Chunk::chunkId).containsExactly("b", "a", "c");
    }

    @Test
    void anOffenceInEverydayWordsIsSearchedInTheLawsWordsAsWellAndFused() {
        var chunks = mock(ChunkRepository.class);
        var embeddings = mock(EmbeddingClient.class);
        String asked = "Архи уучихаад жолоодвол яах вэ?";
        when(embeddings.embedQuery(asked)).thenReturn("[1]");
        when(embeddings.embedQuery(LawWords.of(asked))).thenReturn("[2]");
        when(chunks.nearest(eq("[1]"), any(), anyInt())).thenReturn(List.of(chunk("a"), chunk("b")));
        when(chunks.nearest(eq("[2]"), any(), anyInt())).thenReturn(List.of(chunk("b"), chunk("p5")));
        var r = new HybridRetriever(chunks, embeddings);

        // Found by both first, then what the law's words found, which count
        // twice: p5 second in them comes before a first in the question's.
        assertThat(r.search(asked, null, 3)).extracting(Chunk::chunkId).containsExactly("b", "p5", "a");

        // A question that names no offence is searched once, as typed.
        when(embeddings.embedQuery("Хурдны хязгаар хэд вэ?")).thenReturn("[1]");
        assertThat(r.search("Хурдны хязгаар хэд вэ?", null, 3)).extracting(Chunk::chunkId).containsExactly("a", "b");
        verify(embeddings, times(1)).embedQuery(LawWords.of(asked));
    }

    @Test
    void citationUsesTheOrdinalFromTheHeading() {
        var c = new Chunk("zorchil:14.11:p5", "zorchil", "14.11", "5",
                "14.11 дүгээр зүйл. Усан замын", "t", null, 0);
        assertThat(c.citation()).isEqualTo("14.11 дүгээр зүйлийн 5 дахь хэсэг");
        var d = new Chunk("durem:12.2", "durem", "12.2", null, "Арван хоёр. Хурд > 12.2",
                "t", null, 0);
        assertThat(d.citation()).isEqualTo("Замын хөдөлгөөний дүрмийн 12.2");
    }

    @Test
    void aSubChunkIsCitedByEveryPartShownNotOnlyItsFirst() {
        String text = "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих\n"
                + "1.Эрхгүй жолоодсон бол торгоно.\n2.Жолоог шилжүүлсэн бол торгоно.\n"
                + "5.Жолооч:\n5.1.согтуурсан үедээ жолоодсон;\n5.3.зайлсхийсэн бол торгоно.\n"
                + "6.Ядарсан үедээ жолоодсон бол торгоно.";
        var p1 = new Chunk("zorchil:14.7:p1", "zorchil", "14.7", "1",
                "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих", text, null, 0);
        // The heading line is not a number; the items are.
        assertThat(Chunk.numbersIn(text)).containsExactly("1", "2", "5", "5.1", "5.3", "6");
        assertThat(p1.citationOf(text)).isEqualTo("14.7 дугаар зүйлийн 1–6 дахь хэсэг");
        // A sub-chunk that starts at an item, and one that ends at one.
        var p54 = new Chunk("zorchil:13.10:p5.4", "zorchil", "13.10", "5.4", "13.10 дугаар зүйл. Мал",
                "13.10 дугаар зүйл. Мал\n5.4.Нэг;\n5.5.Хоёр;\n6.Гурав.", null, 0);
        assertThat(p54.citationOf(p54.text())).isEqualTo("13.10 дугаар зүйлийн 5.4–6 дахь хэсэг");
        assertThat(p54.citationOf(p54.text().substring(0, p54.text().indexOf("6.")))).isEqualTo("13.10 дугаар зүйлийн 5.4–5.5 дахь хэсэг");
        // Its parts start at the lines no deeper than the first: the items of 5 stay in 5.
        assertThat(Chunk.partStarts(text)).extracting(i -> text.substring(i, i + 2))
                .containsExactly("1.", "2.", "5.", "6.");
        assertThat(Chunk.partStarts(p54.text())).extracting(i -> p54.text().substring(i, i + 3))
                .containsExactly("5.4", "5.5", "6.Г");
        // Shown from a later part on (an excerpt): cited from there. A part
        // with its items, alone, is that part.
        assertThat(p1.citationOf("14.7 дугаар зүйл. Х\n…\n5.Жолооч:\n5.1.согтуурсан;\n…"))
                .isEqualTo("14.7 дугаар зүйлийн 5 дахь хэсэг");
        assertThat(p1.citationOf("14.7 дугаар зүйл. Х\n…\n5.Жолооч:\n5.1.согтуурсан;\n6.Ядарсан."))
                .isEqualTo("14.7 дугаар зүйлийн 5–6 дахь хэсэг");
        var p5 = new Chunk("zorchil:14.7:p5", "zorchil", "14.7", "5", p1.headingPath(),
                "14.7 дугаар зүйл. Х\n5.Жолооч:\n5.1.согтуурсан;\n5.3.зайлсхийсэн бол торгоно.", null, 0);
        assertThat(p5.citationOf(p5.text())).isEqualTo("14.7 дугаар зүйлийн 5 дахь хэсэг");
        // The one part a text shows, items and all; none when it shows several.
        assertThat(Chunk.onlyPart(p5.text())).isEqualTo("5");
        assertThat(Chunk.onlyPart("14.7 дугаар зүйл. Х\n…\n5.Жолооч:\n5.1.согтуурсан;\n…")).isEqualTo("5");
        assertThat(Chunk.onlyPart("13.10 дугаар зүйл. Мал\n5.4.Нэг;")).isEqualTo("5.4");
        assertThat(Chunk.onlyPart(text)).isNull();
        assertThat(Chunk.onlyPart(p54.text())).isNull();
        assertThat(Chunk.onlyPart("12.Нэг.\n12¹.Хоёр.")).isNull();
        assertThat(Chunk.onlyPart("14.7 дугаар зүйл. Х\nДугааргүй өгүүлбэр.")).isNull();
        assertThat(p1.citationOf(text.substring(0, text.indexOf("6.Ядарсан")))).isEqualTo("14.7 дугаар зүйлийн 1–5.3 дахь хэсэг");
        // Cut to fit: the parts left in what was shown.
        assertThat(p1.citationOf(text.substring(0, text.indexOf("5.Жолооч")))).isEqualTo("14.7 дугаар зүйлийн 1–2 дахь хэсэг");
        assertThat(p1.citationOf(text.substring(0, text.indexOf("2.Жолоог")))).isEqualTo("14.7 дугаар зүйлийн 1 дахь хэсэг");
        // A part inserted by amendment; a number earlier than the first is no range.
        var p12 = new Chunk("zorchil:14.7:p12", "zorchil", "14.7", "12", p1.headingPath(),
                "12.Нэг.\n12¹.Хоёр.", null, 0);
        assertThat(p12.citationOf(p12.text())).isEqualTo("14.7 дугаар зүйлийн 12–12¹ дахь хэсэг");
        assertThat(p12.citationOf("12.Нэг.\n3.Гурав.")).isEqualTo("14.7 дугаар зүйлийн 12 дахь хэсэг");
        // A clause of the rules, and a whole article, are cited as before.
        var d = new Chunk("durem:12.2", "durem", "12.2", null, "Арван хоёр. Хурд > 12.2", "12.2.Хурд.\n1.Нэг.", null, 0);
        assertThat(d.citationOf(d.text())).isEqualTo("Замын хөдөлгөөний дүрмийн 12.2");
        var whole = new Chunk("zorchil:14.11", "zorchil", "14.11", null, "14.11 дүгээр зүйл. Усан замын", "1.А\n2.Б", null, 0);
        assertThat(whole.citationOf(whole.text())).isEqualTo("14.11 дүгээр зүйл");
    }

    @Test
    void lexicalTermsAreContentWordsNotTheWholeQuestion() {
        // The whole question as one pattern never cleared word_similarity's
        // threshold; each content word is matched on its own instead.
        assertThat(HybridRetriever.lexicalTerms(
                "Улаан гэрлээр гарсан гэж камерт баригдаад мессеж ирлээ. Хэдэн төгрөгийн торгууль вэ?"))
                .containsExactly("улаан", "гэрлээр", "гарсан", "камерт", "баригдаад",
                        "мессеж", "ирлээ", "төгрөгийн", "торгууль");
        assertThat(HybridRetriever.lexicalTerms("14.7 бол юу вэ?")).isEmpty();
        assertThat(HybridRetriever.lexicalTerms(null)).isEmpty();
    }
}
