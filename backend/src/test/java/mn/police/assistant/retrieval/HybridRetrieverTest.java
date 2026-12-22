package mn.police.assistant.retrieval;

import mn.police.assistant.retrieval.HybridRetriever.Chunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
    void citationUsesTheOrdinalFromTheHeading() {
        var c = new Chunk("zorchil:14.11:p5", "zorchil", "14.11", "5",
                "14.11 дүгээр зүйл. Усан замын", "t", null, 0);
        assertThat(c.citation()).isEqualTo("14.11 дүгээр зүйлийн 5 дахь хэсэг");
        var d = new Chunk("durem:12.2", "durem", "12.2", null, "Арван хоёр. Хурд > 12.2",
                "t", null, 0);
        assertThat(d.citation()).isEqualTo("Замын хөдөлгөөний дүрмийн 12.2");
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
