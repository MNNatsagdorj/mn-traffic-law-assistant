package mn.police.assistant.retrieval;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Every query on {@code chunk}, the article text the product searches and
 * cites. Only provisions in force (in_force_to IS NULL) are returned.
 *
 * <p>{@link HybridRetriever} decides which of these to run and how to combine
 * them; what each one asks the database is here.
 */
@Repository
public class ChunkRepository {

    private final JdbcClient jdbc;

    public ChunkRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /**
     * Every distinct word of the provisions in force, as written: the words
     * {@link LatinMongolian} reads a question in Latin letters against. Some
     * ten thousand.
     */
    public List<String> words() {
        return jdbc.sql("""
                SELECT DISTINCT w
                FROM chunk, regexp_split_to_table(text, '[^А-Яа-яЁёӨөҮү]+') AS w
                WHERE in_force_to IS NULL AND w <> ''
                """)
                .query(String.class)
                .list();
    }

    /**
     * These chunks, those of them in force, in the order of {@code ids}: what
     * a reviewed answer cites (FaqService), and what staff pick for one.
     */
    public List<Chunk> inForce(List<String> ids) {
        if (ids.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT chunk_id, law_id, article, part, heading_path, text,
                       last_amended_year, 1.0 AS score
                FROM chunk
                WHERE chunk_id = ANY(:ids) AND in_force_to IS NULL
                ORDER BY array_position(CAST(:ids AS text[]), chunk_id)
                """)
                .param("ids", ids.toArray(new String[0]))
                .query(Chunk.class)
                .list();
    }

    /** The parts of one article, in the order they are printed. */
    public List<Chunk> article(String lawId, String article) {
        // part is TEXT ('1', '2', ... '12'); order it numerically so part 10
        // does not land between 1 and 2. Non-numeric parts sort last.
        return jdbc.sql("""
                SELECT chunk_id, law_id, article, part, heading_path, text,
                       last_amended_year, 1.0 AS score
                FROM chunk
                WHERE law_id = :law AND article = :article
                  AND in_force_to IS NULL
                ORDER BY part IS NOT NULL,
                         CASE WHEN part ~ '^[0-9]+$' THEN part::int END NULLS LAST,
                         part
                """)
                .param("law", lawId)
                .param("article", article)
                .query(Chunk.class)
                .list();
    }

    /**
     * Dense arm: the chunks nearest to {@code vector} by cosine distance,
     * nearest first; score is the cosine similarity.
     *
     * @param vector    the query embedding in pgvector's text form, '[x,y,...]'
     * @param lawFilter law ids to search in; null or empty searches every law
     */
    public List<Chunk> nearest(String vector, List<String> lawFilter, int limit) {
        return jdbc.sql("""
                SELECT chunk_id, law_id, article, part, heading_path, text,
                       last_amended_year,
                       1 - (embedding <=> CAST(:vec AS vector)) AS score
                FROM chunk
                WHERE embedding IS NOT NULL
                  AND in_force_to IS NULL
                  AND (:noFilter OR law_id = ANY(:laws))
                ORDER BY embedding <=> CAST(:vec AS vector)
                LIMIT :lim
                """)
                .param("vec", vector)
                .param("noFilter", lawFilter == null || lawFilter.isEmpty())
                .param("laws", lawFilter == null ? new String[0]
                        : lawFilter.toArray(new String[0]))
                .param("lim", limit)
                .query(Chunk.class)
                .list();
    }

    /**
     * Lexical arm: each query word is matched on its own with word_similarity()
     * (`tok <% text`, indexable by the trigram GIN index), weighted by how rare
     * it is in the corpus, and summed per chunk.
     *
     * <p>The first version matched the whole question at once (`text %> :q`).
     * word_similarity(q, text) asks how much of q appears as one contiguous
     * stretch of text, and a sentence-long question never clears the 0.6
     * threshold against any article: the arm returned nothing for 71 of 71
     * benchmark questions, so "hybrid" search was dense-only.
     *
     * <p>word_similarity per word, not equality, so that хууль / хуулийн /
     * хуулиар still meet: they share most trigrams. The rarity weight keeps
     * words every article contains (тээврийн, хэрэгсэл) from deciding the rank.
     *
     * @param terms     the words to match ({@link HybridRetriever#lexicalTerms}); not empty
     * @param lawFilter law ids to search in; null or empty searches every law
     */
    public List<Chunk> lexical(List<String> terms, List<String> lawFilter, int limit) {
        return jdbc.sql("""
                WITH q AS (SELECT DISTINCT unnest(CAST(:terms AS text[])) AS tok),
                m AS (
                    SELECT c.chunk_id, q.tok,
                           GREATEST(word_similarity(q.tok, c.text),
                                    word_similarity(q.tok, COALESCE(c.heading_path, ''))) AS ws
                    FROM chunk c
                    JOIN q ON (q.tok <% c.text OR q.tok <% COALESCE(c.heading_path, ''))
                    WHERE c.in_force_to IS NULL
                      AND (:noFilter OR c.law_id = ANY(:laws))
                ),
                df AS (SELECT tok, count(*) AS n FROM m GROUP BY tok),
                total AS (
                    SELECT count(*)::float8 AS n FROM chunk
                    WHERE in_force_to IS NULL AND (:noFilter OR law_id = ANY(:laws))
                ),
                ranked AS (
                    SELECT m.chunk_id, SUM(m.ws * ln(1 + total.n / df.n)) AS score
                    FROM m JOIN df USING (tok) CROSS JOIN total
                    GROUP BY m.chunk_id
                )
                SELECT c.chunk_id, c.law_id, c.article, c.part, c.heading_path, c.text,
                       c.last_amended_year, r.score
                FROM ranked r JOIN chunk c USING (chunk_id)
                ORDER BY r.score DESC, c.chunk_id
                LIMIT :lim
                """)
                .param("terms", terms.toArray(new String[0]))
                .param("noFilter", lawFilter == null || lawFilter.isEmpty())
                .param("laws", lawFilter == null ? new String[0]
                        : lawFilter.toArray(new String[0]))
                .param("lim", limit)
                .query(Chunk.class)
                .list();
    }
}
