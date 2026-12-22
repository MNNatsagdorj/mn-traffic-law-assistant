package mn.police.assistant.retrieval;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Hybrid retrieval over Postgres: dense (pgvector cosine) + lexical (pg_trgm),
 * fused with reciprocal rank fusion.
 *
 * <p>Written against JdbcClient rather than Spring AI's VectorStore on purpose.
 * VectorStore gives you similarity search and metadata filters; it does not
 * give you a second lexical arm or control over fusion, and for Mongolian the
 * lexical arm is not optional. Trigram similarity is what recovers
 * хууль/хуулийн/хуулиар as the same stem, since Postgres has no Mongolian text
 * search configuration and 'simple' tsvector does no stemming at all.
 *
 * <p>RRF is used instead of weighted score blending because cosine similarity
 * and trigram similarity are not on comparable scales, and the right weight
 * changes per query. Rank fusion sidesteps the calibration problem entirely.
 *
 * <p>As configured by default (app.retrieval.lexical-weight=0) search is
 * dense-only: see {@link #lexicalWeight}. Exact article lookups never go
 * through here; they use {@link #getArticle}.
 */
@Component
public class HybridRetriever {

    private static final int ARM_LIMIT = 50;   // candidates per arm
    private static final int RRF_K = 60;       // standard RRF damping constant

    private final JdbcClient jdbc;
    private final EmbeddingClient embeddings;
    /**
     * The lexical arm's RRF weight relative to dense (1.0); 0 skips the arm.
     * Defaults to 0: on both synthetic question sets every weight tried
     * (1.0, 0.5, 0.3, 0.2) ranked worse than dense alone, and the arm costs
     * seconds per query. Re-run RetrievalBenchmarkTest on real questions —
     * typos and Latin-script Mongolian are where it may earn its place.
     */
    private final double lexicalWeight;

    @Autowired
    public HybridRetriever(JdbcClient jdbc, EmbeddingClient embeddings,
                           @Value("${app.retrieval.lexical-weight:0.0}") double lexicalWeight) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.lexicalWeight = lexicalWeight;
    }

    public HybridRetriever(JdbcClient jdbc, EmbeddingClient embeddings) {
        this(jdbc, embeddings, 0.0);
    }

    public List<Chunk> search(String query, List<String> lawFilter, int topK) {
        List<Chunk> dense = denseArm(query, lawFilter);
        if (lexicalWeight <= 0) return dense.stream().limit(topK).toList();
        List<Chunk> lexical = lexicalArm(query, lawFilter);
        return fuse(List.of(dense, lexical), new double[]{1.0, lexicalWeight}, topK);
    }

    /** Exact lookup by article number. No embeddings — a citation must resolve
     *  deterministically, never by nearest neighbour. */
    public List<Chunk> getArticle(String lawId, String article) {
        article = normalizeArticle(article);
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

    List<Chunk> denseArm(String query, List<String> lawFilter) {
        String vec = embeddings.embedQuery(query);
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
                .param("vec", vec)
                .param("noFilter", lawFilter == null || lawFilter.isEmpty())
                .param("laws", lawFilter == null ? new String[0]
                        : lawFilter.toArray(new String[0]))
                .param("lim", ARM_LIMIT)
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
     */
    List<Chunk> lexicalArm(String query, List<String> lawFilter) {
        String[] terms = lexicalTerms(query).toArray(new String[0]);
        if (terms.length == 0) return List.of();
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
                .param("terms", terms)
                .param("noFilter", lawFilter == null || lawFilter.isEmpty())
                .param("laws", lawFilter == null ? new String[0]
                        : lawFilter.toArray(new String[0]))
                .param("lim", ARM_LIMIT)
                .query(Chunk.class)
                .list();
    }

    /** Question words that are not on their own a reason to pick an article. */
    private static final java.util.Set<String> STOP = java.util.Set.of(
            "байна", "байгаа", "байсан", "байдаг", "болох", "болно", "болсон",
            "гэсэн", "гэвэл", "тэгвэл", "хэрэв", "хэрэгтэй", "миний", "надад",
            "намайг", "чадах", "ямар", "хэдэн", "хэзээ", "хаана", "яагаад",
            "одоо", "дээр", "юунд", "эсвэл", "гэхдээ", "бэ", "вэ");

    /**
     * Lower-cased letter runs of four or more characters, stop words removed,
     * at most 16. Shorter runs are mostly particles (бол, уу, юу, вэ) and give
     * trigram matches all over the corpus.
     */
    static List<String> lexicalTerms(String query) {
        if (query == null) return List.of();
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String w : query.toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}]+")) {
            if (w.length() >= 4 && !STOP.contains(w)) out.add(w);
            if (out.size() == 16) break;
        }
        return List.copyOf(out);
    }

    /**
     * Articles inserted by amendment are numbered with a superscript (12¹) and
     * stored that way, matching the printed law. The model or a user will type
     * "12^1" or "12-1"; accept those spellings. "12.1" is NOT the same article
     * (it is part 1 of article 12) and is left alone.
     */
    public static String normalizeArticle(String article) {
        if (article == null) return null;
        String a = article.trim();
        String sup = "⁰¹²³⁴⁵⁶⁷⁸⁹";
        StringBuilder out = new StringBuilder(a.length());
        for (int i = 0; i < a.length(); i++) {
            char c = a.charAt(i);
            if ((c == '^' || c == '-') && i + 1 < a.length()
                    && Character.isDigit(a.charAt(i + 1))) {
                out.append(sup.charAt(a.charAt(i + 1) - '0'));
                i++;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    static List<Chunk> fuse(List<List<Chunk>> runs, int topK) {
        double[] equal = new double[runs.size()];
        java.util.Arrays.fill(equal, 1.0);
        return fuse(runs, equal, topK);
    }

    /** RRF with a weight per run: run r at rank i contributes w[r] / (k + i + 1). */
    static List<Chunk> fuse(List<List<Chunk>> runs, double[] weights, int topK) {
        Map<String, Double> scores = new HashMap<>();
        Map<String, Chunk> pool = new HashMap<>();
        for (int r = 0; r < runs.size(); r++) {
            List<Chunk> run = runs.get(r);
            for (int i = 0; i < run.size(); i++) {
                Chunk c = run.get(i);
                scores.merge(c.chunkId(), weights[r] / (RRF_K + i + 1), Double::sum);
                pool.putIfAbsent(c.chunkId(), c);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(topK)
                .map(e -> pool.get(e.getKey()).withScore(e.getValue()))
                .toList();
    }

    public record Chunk(String chunkId, String lawId, String article, String part,
                        String headingPath, String text, Integer lastAmendedYear,
                        double score) {
        Chunk withScore(double s) {
            return new Chunk(chunkId, lawId, article, part, headingPath, text,
                    lastAmendedYear, s);
        }
        /**
         * Human-readable citation. Laws are cited as "14.7 дугаар зүйлийн 5
         * дахь хэсэг"; the ordinal (дугаар/дүгээр) follows vowel harmony, so
         * it is taken from heading_path where the ingest step preserved it
         * rather than guessed here. Замын хөдөлгөөний дүрэм is a Government
         * resolution with no зүйл at all — its clauses are cited by number.
         */
        public String citation() {
            String base;
            int z = headingPath == null ? -1 : headingPath.indexOf(" зүйл");
            if (z > 0) {
                base = headingPath.substring(0, z) + " зүйл";      // "14.7 дугаар зүйл"
            } else if ("durem".equals(lawId)) {
                base = "Замын хөдөлгөөний дүрмийн " + article;
            } else {
                base = article + " дугаар зүйл";
            }
            if (part == null || part.isBlank() || part.equals(article)) {
                return base;
            }
            return z > 0 ? base + "ийн " + part + " дахь хэсэг" : base;
        }
    }
}
