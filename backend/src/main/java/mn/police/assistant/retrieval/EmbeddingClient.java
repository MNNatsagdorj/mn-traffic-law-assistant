package mn.police.assistant.retrieval;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

/**
 * Query embeddings from TEI's /embed, on the same model embed_load.py used for
 * the corpus (bge-m3). Model and dimension must match vector(N) in init.sql:
 * a mismatch fails here, loudly, rather than as a nearest-neighbour search
 * over meaningless distances.
 */
@Component
public class EmbeddingClient {

    private final RestClient http;
    private final int dim;

    public EmbeddingClient(RestClient.Builder builder,
                           @Value("${app.embedding.base-url:http://localhost:8081}") String baseUrl,
                           @Value("${app.embedding.dim:1024}") int dim) {
        this.http = builder.baseUrl(baseUrl).build();
        this.dim = dim;
    }

    /** The query vector in pgvector's text form, '[x,y,...]'. */
    public String embedQuery(String text) {
        float[][] out = http.post().uri("/embed")
                .contentType(MediaType.APPLICATION_JSON)
                // normalize: the corpus vectors were normalised the same way.
                // truncate: a long pasted question must not become a 413.
                .body(Map.of("inputs", List.of(text), "normalize", true, "truncate", true))
                .retrieve()
                .body(float[][].class);
        if (out == null || out.length != 1 || out[0] == null) {
            throw new IllegalStateException("TEI returned no embedding");
        }
        if (out[0].length != dim) {
            throw new IllegalStateException("embedding has " + out[0].length
                    + " dimensions, schema expects " + dim
                    + ": the TEI model does not match vector(N) in init.sql");
        }
        return toVectorLiteral(out[0]);
    }

    static String toVectorLiteral(float[] v) {
        StringBuilder sb = new StringBuilder(v.length * 12).append('[');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }
}
