package mn.police.assistant.retrieval;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Hybrid retrieval over Postgres: dense (pgvector cosine) + lexical (pg_trgm),
 * fused with reciprocal rank fusion.
 *
 * <p>The SQL is in {@link ChunkRepository}, written against JdbcClient rather
 * than Spring AI's VectorStore on purpose.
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
 * dense-only: see {@link #lexicalWeight}. A question that names an offence
 * in everyday words is searched in the law's words for it as well, and the
 * two fused ({@link #search}, {@link LawWords}). Exact article lookups never
 * go through here; they use {@link #getArticle}.
 */
@Component
public class HybridRetriever {

    private static final int ARM_LIMIT = 50;   // candidates per arm
    private static final int RRF_K = 60;       // standard RRF damping constant
    /**
     * The search in the law's words counts twice the question's. The
     * question's own words find what shares them ("гэрэл" is a car's lights
     * too: 14.7 parts 14, 16, 41), and at the same weight those came before
     * the offence only the law's words found (README item 48).
     */
    static final double LAW_WORDS_WEIGHT = 2.0;

    private final ChunkRepository chunks;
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
    public HybridRetriever(ChunkRepository chunks, EmbeddingClient embeddings,
                           @Value("${app.retrieval.lexical-weight:0.0}") double lexicalWeight) {
        this.chunks = chunks;
        this.embeddings = embeddings;
        this.lexicalWeight = lexicalWeight;
    }

    public HybridRetriever(ChunkRepository chunks, EmbeddingClient embeddings) {
        this(chunks, embeddings, 0.0);
    }

    /**
     * The query's nearest chunks; when it names an offence in everyday words,
     * fused with those of the law's words for it ({@link LawWords}), which
     * count twice ({@link #LAW_WORDS_WEIGHT}). On 30 wordings of drunk
     * driving and the phone at the wheel, the provision was among the first
     * five for 22 searched as typed and 27 fused (README item 46); on 10 of a
     * red light, 3 and 8 (item 48).
     *
     * <p>Of what is found, a provision for a particular case (someone whose
     * licence was taken, a vehicle with sirens) comes last unless the query
     * names the case ({@link ParticularCase}).
     */
    public List<Chunk> search(String query, List<String> lawFilter, int topK) {
        return ParticularCase.last(found(query, lawFilter, topK), query);
    }

    private List<Chunk> found(String query, List<String> lawFilter, int topK) {
        List<List<Chunk>> runs = new java.util.ArrayList<>();
        List<Double> weights = new java.util.ArrayList<>();
        runs.add(denseArm(query, lawFilter));
        weights.add(1.0);
        String inLawWords = LawWords.of(query);
        if (inLawWords != null) {
            runs.add(denseArm(inLawWords, lawFilter));
            weights.add(LAW_WORDS_WEIGHT);
        }
        if (lexicalWeight > 0) {
            runs.add(lexicalArm(query, lawFilter));
            weights.add(lexicalWeight);
        }
        if (runs.size() == 1) return runs.get(0).stream().limit(topK).toList();
        return fuse(runs, weights.stream().mapToDouble(Double::doubleValue).toArray(), topK);
    }

    /** Exact lookup by article number. No embeddings — a citation must resolve
     *  deterministically, never by nearest neighbour. */
    public List<Chunk> getArticle(String lawId, String article) {
        return chunks.article(lawId, normalizeArticle(article));
    }

    List<Chunk> denseArm(String query, List<String> lawFilter) {
        return chunks.nearest(embeddings.embedQuery(query), lawFilter, ARM_LIMIT);
    }

    /** Matches the question's content words one by one: see {@link ChunkRepository#lexical}. */
    List<Chunk> lexicalArm(String query, List<String> lawFilter) {
        List<String> terms = lexicalTerms(query);
        if (terms.isEmpty()) return List.of();
        return chunks.lexical(terms, lawFilter, ARM_LIMIT);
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
     * trigram matches all over the corpus. Also what LawTools.excerpt picks
     * a long hit's parts by.
     */
    public static List<String> lexicalTerms(String query) {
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
}
