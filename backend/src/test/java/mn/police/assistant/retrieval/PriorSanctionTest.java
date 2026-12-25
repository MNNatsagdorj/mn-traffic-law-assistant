package mn.police.assistant.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PriorSanctionTest {

    static final Chunk CRIME = new Chunk("eruugiin:27.10:p5", "eruugiin", "27.10", "5",
            "27.10 дугаар зүйл. Тээврийн хэрэгслийн хөдөлгөөний аюулгүй байдал, ашиглалтын журам зөрчих",
            "27.10 дугаар зүйл. Х\n5.Тээврийн хэрэгсэл жолоодох эрхээ хасуулсан хүн согтуурсан, мансуурсан"
                    + " үедээ тээврийн хэрэгсэл жолоодсон бол ... хорих ял шийтгэнэ.", null, 0);
    static final Chunk OFFENCE = new Chunk("zorchil:14.7:p5", "zorchil", "14.7", "5", "14.7 дугаар зүйл. Х",
            "14.7 дугаар зүйл. Х\n5.Жолооч согтуурсан, мансуурсан үедээ тээврийн хэрэгсэл жолоодсон бол ...", null, 0);
    static final Chunk RULE = new Chunk("durem:3.7:p3.7", "durem", "3.7", "3.7", "Гурав. Жолоочийн үүрэг > 3.7",
            "3.7.Жолоочид согтуурсан үедээ жолоодохыг хориглоно.", null, 0);

    static List<String> ids(List<Chunk> hits) {
        return hits.stream().map(Chunk::chunkId).toList();
    }

    @Test
    void aProvisionForSomeoneWhoseLicenceWasTakenComesLastUnlessTheQuestionSaysSo() {
        List<Chunk> found = List.of(CRIME, RULE, OFFENCE);
        // The others keep their order.
        assertThat(ids(PriorSanction.last(found, "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?")))
                .containsExactly("durem:3.7:p3.7", "zorchil:14.7:p5", "eruugiin:27.10:p5");
        // Asking whether it will be taken is an ordinary drunk driver's question.
        assertThat(ids(PriorSanction.last(found, "Согтуу жолоодсон бол жолооны үнэмлэхээ хасуулах уу?")).get(0))
                .isEqualTo("durem:3.7:p3.7");
        assertThat(ids(PriorSanction.last(found, "Согтуу жолооч эрхээ хэдэн сараар хасуулдаг вэ?")).get(0))
                .isEqualTo("durem:3.7:p3.7");

        // Said taken already, or again: as found.
        for (String said : List.of(
                "Үнэмлэх хасуулсан байхдаа согтуу жолоодвол яах вэ?",
                "Эрхээ хасуулчихаад согтуу жолоодвол?",
                "Жолооны үнэмлэх хураалгасан хүн согтуу жолоодвол",
                "Эрх хасалттай үедээ архи уугаад жолоодвол",
                "Дахин согтуу жолоодвол яах вэ?",
                "Хоёр дахь удаагаа согтуу баригдвал",
                "Өмнө нь согтуу жолоодож байсан")) {
            assertThat(PriorSanction.last(found, said)).as(said).isSameAs(found);
        }
    }

    @Test
    void withoutSuchAProvisionTheHitsAreAsFound() {
        List<Chunk> found = List.of(RULE, OFFENCE);
        assertThat(PriorSanction.last(found, "Согтуу жолоодвол яах вэ?")).isSameAs(found);
        assertThat(PriorSanction.last(List.of(), null)).isEmpty();
    }

    @Test
    void theSearchPutsItLast() {
        var chunks = mock(ChunkRepository.class);
        var embeddings = mock(EmbeddingClient.class);
        String asked = "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?";
        when(embeddings.embedQuery(anyString())).thenReturn("[1]");
        when(chunks.nearest(eq("[1]"), any(), anyInt())).thenReturn(List.of(CRIME, OFFENCE, RULE));
        var r = new HybridRetriever(chunks, embeddings);
        // Still among the hits asked for: last of them.
        assertThat(ids(r.search(asked, null, 3)))
                .containsExactly("zorchil:14.7:p5", "durem:3.7:p3.7", "eruugiin:27.10:p5");
    }
}
