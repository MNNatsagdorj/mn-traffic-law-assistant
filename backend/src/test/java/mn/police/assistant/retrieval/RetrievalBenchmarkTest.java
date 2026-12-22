package mn.police.assistant.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import mn.police.assistant.retrieval.HybridRetriever.Chunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The Phase 0 benchmark, re-run through the code that serves production:
 * HybridRetriever's pgvector dense arm and pg_trgm lexical arm, fused by its
 * RRF at several lexical weights (app.retrieval.lexical-weight; 0 = dense
 * only, the default). eval_retrieval.py measured a BM25 character-n-gram arm in Python,
 * which is not what the backend runs. Prints a table; asserts nothing.
 *
 *   IT_DB_URL=jdbc:postgresql://127.0.0.1:55432/traffic \
 *   IT_TEI_URL=http://127.0.0.1:58081 mvn test -Dtest=RetrievalBenchmarkTest
 */
@EnabledIfEnvironmentVariable(named = "IT_TEI_URL", matches = ".+")
class RetrievalBenchmarkTest {

    static final int[] KS = {1, 5, 8, 10, 20};

    @Test
    void benchmark() throws IOException {
        var ds = new DriverManagerDataSource(System.getenv("IT_DB_URL"), "traffic", "traffic");
        var jdbc = JdbcClient.create(ds);
        var emb = new EmbeddingClient(RestClient.builder(), System.getenv("IT_TEI_URL"), 1024);
        var r = new HybridRetriever(jdbc, emb);

        for (String file : List.of("questions_answerable.jsonl", "questions_procedural.jsonl")) {
            List<JsonNode> qs = load(Path.of("..", file));
            Map<String, List<double[]>> scores = new LinkedHashMap<>();
            int lexicalEmpty = 0;
            long t0 = System.nanoTime();
            for (JsonNode q : qs) {
                String text = q.get("q").asText();
                List<Chunk> dense = r.denseArm(text, null);
                List<Chunk> lexical = r.lexicalArm(text, null);
                if (lexical.isEmpty()) lexicalEmpty++;
                Map<String, List<Chunk>> runs = new LinkedHashMap<>();
                runs.put("pg_trgm lexical", lexical);
                runs.put("bge-m3 dense (default)", dense);
                for (double w : new double[]{1.0, 0.5, 0.3, 0.2}) {
                    runs.put("hybrid RRF lexical×" + w,
                            HybridRetriever.fuse(List.of(dense, lexical), new double[]{1.0, w}, 20));
                }
                runs.forEach((name, ranked) ->
                        scores.computeIfAbsent(name, k -> new ArrayList<>()).add(metrics(ranked, q)));
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            System.out.printf("%n== %s (n=%d scored, %d ms/question) ==%n", file, qs.size(), ms / Math.max(1, qs.size()));
            System.out.printf("%-26s %8s %8s %8s %8s %8s %8s%n", "configuration",
                    "R@1", "R@5", "R@8*", "R@10", "R@20", "MRR");
            scores.forEach((name, rows) -> {
                double[] mean = new double[KS.length + 1];
                rows.forEach(m -> { for (int i = 0; i < m.length; i++) mean[i] += m[i] / rows.size(); });
                Object[] args = new Object[mean.length + 1];
                args[0] = name;
                for (int i = 0; i < mean.length; i++) args[i + 1] = mean[i];
                System.out.printf("%-26s" + " %8.3f".repeat(mean.length) + "%n", args);
            });
            System.out.printf("lexical arm returned nothing for %d of %d questions%n", lexicalEmpty, qs.size());
        }
        System.out.println("* R@8: searchLaw hands the model the top 8.");
    }

    static double[] metrics(List<Chunk> ranked, JsonNode q) {
        Function<Chunk, Boolean> hit = c -> {
            List<String> laws = Arrays.stream(q.get("expected_law").asText().split(","))
                    .map(String::strip).filter(s -> !s.isEmpty()).toList();
            if (!laws.contains(c.lawId())) return false;
            JsonNode art = q.get("expected_article");
            return art == null || art.isNull() || art.asText().equals(c.article());
        };
        double[] out = new double[KS.length + 1];
        int first = -1;
        for (int i = 0; i < ranked.size(); i++) if (hit.apply(ranked.get(i))) { first = i; break; }
        for (int k = 0; k < KS.length; k++) out[k] = first >= 0 && first < KS[k] ? 1 : 0;
        out[KS.length] = first >= 0 ? 1.0 / (first + 1) : 0;
        return out;
    }

    static List<JsonNode> load(Path p) throws IOException {
        var m = new ObjectMapper();
        List<JsonNode> out = new ArrayList<>();
        for (String line : Files.readAllLines(p)) {
            if (line.isBlank()) continue;
            JsonNode q = m.readTree(line);
            if (q.hasNonNull("expected_law") && !q.get("expected_law").asText().isBlank()) out.add(q);
        }
        return out;
    }
}
