package mn.police.assistant.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.AnswerContract.Option;
import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import mn.police.assistant.retrieval.ChunkRepository;
import mn.police.assistant.retrieval.EmbeddingClient;
import mn.police.assistant.retrieval.HybridRetriever;
import mn.police.assistant.tools.LawTools;
import mn.police.assistant.tools.LawTools.SearchHit;
import mn.police.assistant.tools.PenaltyRepository;
import mn.police.assistant.tools.ProcedureRepository;
import mn.police.assistant.tools.ProcedureTools;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Mongolian generation probe (README, "What data residency invalidates": measure
 * generation quality on its own before trusting the chat flow).
 *
 * <p>The final turn of the real flow, replayed: the production system prompt
 * and format instructions, the question, then the tool calls and the results
 * the real tools return from the loaded database. The model writes the
 * AnswerContract; the probe reports whether it parses, whether
 * {@link AnswerValidator} accepts it, how much of the prose is in Cyrillic,
 * and the time it took.
 *
 * <p>Two steps because embeddings and the model may not fit in memory together:
 * <pre>
 *   IT_DB_URL=… IT_TEI_URL=… IT_PROBE_FILE=probe_hits.json  mvn test -Dtest=GenerationProbeTest#dumpSearchHits
 *   IT_DB_URL=… IT_LLM_URL=… IT_PROBE_FILE=probe_hits.json  mvn test -Dtest=GenerationProbeTest#probe
 * </pre>
 */
class GenerationProbeTest {

    static final ObjectMapper M = new ObjectMapper();

    /** id, question, then the tool calls a model would make after searching. */
    record Probe(String id, String q, String penaltyPart, String deadlineKind) {}

    static final List<Probe> PROBES = List.of(
            new Probe("p012", "Согтуугаар баригдлаа. Одоо юу болох вэ, ямар дараалалтай явах вэ?",
                    "5", "appeal"),
            new Probe("p001", "Камерын торгууль ирлээ. Би зөрчөөгүй гэж бодож байна. "
                    + "Хаана, хэдэн хоногийн дотор гомдол гаргах вэ?", null, "appeal"),
            new Probe("p003", "Торгуулиа хэдэн хоногийн дотор төлөх ёстой вэ? "
                    + "Хугацаа хэтэрвэл юу болох вэ?", null, "pay_fine"),
            new Probe("p016", "Би энэ хэргийг шүүхэд өгөх үү, эсвэл торгуулиа төлөх үү? "
                    + "Аль нь надад дээр вэ?", null, "appeal"));

    static JdbcClient jdbc() {
        return JdbcClient.create(new DriverManagerDataSource(System.getenv("IT_DB_URL"),
                "traffic", "traffic"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "IT_TEI_URL", matches = ".+")
    void dumpSearchHits() throws IOException {
        JdbcClient jdbc = jdbc();
        var emb = new EmbeddingClient(RestClient.builder(), System.getenv("IT_TEI_URL"), 1024);
        // IT_SEARCH_HITS, IT_HIT_CHARS: the app.retrieval budget to dump with (8, 1200; "cpu": 5, 700).
        var tools = new LawTools(new HybridRetriever(new ChunkRepository(jdbc), emb), new PenaltyRepository(jdbc), false, false,
                envInt("IT_SEARCH_HITS", 8), envInt("IT_HIT_CHARS", 1200), 0);
        Map<String, List<SearchHit>> out = new LinkedHashMap<>();
        for (Probe p : PROBES) out.put(p.id(), tools.searchLaw(p.q(), null, null));
        M.writerWithDefaultPrettyPrinter().writeValue(Path.of(System.getenv("IT_PROBE_FILE")).toFile(), out);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "IT_LLM_URL", matches = ".+")
    void probe() throws IOException {
        JdbcClient jdbc = jdbc();
        var law = new LawTools(new HybridRetriever(new ChunkRepository(jdbc), null), new PenaltyRepository(jdbc), false, false);
        var proc = new ProcedureTools(new ProcedureRepository(jdbc), false);
        JsonNode dumped = M.readTree(Path.of(System.getenv("IT_PROBE_FILE")).toFile());
        var http = RestClient.builder().baseUrl(System.getenv("IT_LLM_URL"))
                .requestFactory(new org.springframework.http.client.JdkClientHttpRequestFactory(
                        java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()))
                .build();
        String system = ChatService.systemPrompt(false, true);
        String format = ChatService.modelFormat(new BeanOutputConverter<>(AnswerContract.class));
        String only = System.getenv("IT_PROBE_ONLY");

        List<String> report = new ArrayList<>();
        for (Probe p : PROBES) {
            if (only != null && !only.contains(p.id())) continue;
            ToolLedger ledger = new ToolLedger(null);
            List<SearchHit> hits = M.convertValue(dumped.get(p.id()),
                    M.getTypeFactory().constructCollectionType(List.class, SearchHit.class));
            ledger.sawChunks(hits.stream().map(SearchHit::chunkId).toList());

            ArrayNode msgs = M.createArrayNode();
            msgs.addObject().put("role", "system").put("content", system);
            msgs.addObject().put("role", "user").put("content", p.q() + "\n\n" + format);
            addCall(msgs, "c1", "searchLaw", Map.of("query", p.q()), M.writeValueAsString(hits));

            ObjectNode calls = msgs.addObject().put("role", "assistant");
            calls.putNull("content");
            ArrayNode tc = calls.putArray("tool_calls");
            List<ObjectNode> results = new ArrayList<>();
            if (p.penaltyPart() != null) {
                PenaltyRange pr = law.calculatePenalty("zorchil", "14.7", "individual", p.penaltyPart(), null);
                ledger.penalty(pr, 1000);
                tc.add(call("c2", "calculatePenalty", Map.of("law", "zorchil", "article", "14.7",
                        "subject", "individual", "part", p.penaltyPart())));
                results.add(toolMsg("c2", M.writeValueAsString(pr)));
            }
            List<Deadline> dls = proc.getDeadlines(p.deadlineKind(), null, null);
            ledger.deadlines(dls);
            tc.add(call("c3", "getDeadlines", Map.of("kind", p.deadlineKind())));
            results.add(toolMsg("c3", M.writeValueAsString(dls)));
            results.forEach(msgs::add);

            ObjectNode req = M.createObjectNode().put("model", "probe")
                    .put("temperature", 0.2).put("max_tokens", 1800);
            req.set("messages", msgs);

            long t0 = System.nanoTime();
            JsonNode resp = http.post().uri("/v1/chat/completions")
                    .header("Content-Type", "application/json")
                    .body(M.writeValueAsString(req)).retrieve().body(JsonNode.class);
            double secs = (System.nanoTime() - t0) / 1e9;

            String content = resp.at("/choices/0/message/content").asText("");
            int promptTok = resp.at("/usage/prompt_tokens").asInt();
            int genTok = resp.at("/usage/completion_tokens").asInt();
            AnswerContract a = null;
            String parseError = null;
            try {
                a = new BeanOutputConverter<>(AnswerContract.class).convert(ChatService.extractJson(content));
            } catch (RuntimeException e) {
                parseError = e.getClass().getSimpleName();
            }
            var verdict = AnswerValidator.validate(a, ledger);
            String prose = a == null ? content : String.join("\n", proseOf(a));
            report.add(String.format("""
                    ## %s  %s
                    prompt=%d tok, output=%d tok, %.0f s (%.2f tok/s)
                    parsed=%s validator=%s
                    script: %s
                    --- prose ---
                    %s
                    --- raw (first 600 chars) ---
                    %s
                    """, p.id(), p.q(), promptTok, genTok, secs, genTok / secs,
                    a != null ? "yes" : "NO (" + parseError + ")",
                    verdict.ok() ? "ACCEPTED" : "REFUSED: " + verdict.reason(),
                    script(prose) + ", ScriptGuard: " + java.util.Objects.requireNonNullElse(
                            ScriptGuard.problem(prose), "Mongolian"), prose,
                    content.substring(0, Math.min(600, content.length()))));
            System.out.println(report.get(report.size() - 1));
            Files.writeString(Path.of(System.getenv("IT_PROBE_FILE") + ".report.md"),
                    String.join("\n", report));
        }
    }

    static int envInt(String name, int otherwise) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? otherwise : Integer.parseInt(v.strip());
    }

    static List<String> proseOf(AnswerContract a) {
        List<String> out = new ArrayList<>();
        Stream.of(a.situationSummary(), a.escalation()).filter(s -> s != null).forEach(out::add);
        if (a.immediateSteps() != null) out.addAll(a.immediateSteps());
        if (a.options() != null) {
            for (Option o : a.options()) {
                Stream.of(o.labelMn(), o.descriptionMn(), o.costMn()).filter(s -> s != null)
                        .forEach(s -> out.add("· " + s));
            }
        }
        return out;
    }

    /** Letters by script: the code-switching measure. */
    static String script(String s) {
        int cyr = 0, latin = 0, cjk = 0, other = 0, mnOnly = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetter(c)) continue;
            Character.UnicodeScript sc = Character.UnicodeScript.of(c);
            if (sc == Character.UnicodeScript.CYRILLIC) {
                cyr++;
                if ("өүӨҮ".indexOf(c) >= 0) mnOnly++;
            } else if (sc == Character.UnicodeScript.LATIN) latin++;
            else if (sc == Character.UnicodeScript.HAN) cjk++;
            else other++;
        }
        int all = Math.max(1, cyr + latin + cjk + other);
        return String.format("cyrillic %.1f%% (ө/ү %d), latin %d, han %d, other %d",
                100.0 * cyr / all, mnOnly, latin, cjk, other);
    }

    static void addCall(ArrayNode msgs, String id, String name, Map<String, ?> args, String result) {
        ObjectNode a = msgs.addObject().put("role", "assistant");
        a.putNull("content");
        a.putArray("tool_calls").add(call(id, name, args));
        msgs.add(toolMsg(id, result));
    }

    static ObjectNode call(String id, String name, Map<String, ?> args) {
        try {
            ObjectNode c = M.createObjectNode().put("id", id).put("type", "function");
            c.putObject("function").put("name", name).put("arguments", M.writeValueAsString(args));
            return c;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static ObjectNode toolMsg(String id, String content) {
        return M.createObjectNode().put("role", "tool").put("tool_call_id", id).put("content", content);
    }
}
