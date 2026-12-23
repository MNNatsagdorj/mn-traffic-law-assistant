package mn.police.assistant.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import mn.police.assistant.chat.AnswerContract.Confidence;
import mn.police.assistant.pii.PiiCipher;
import mn.police.assistant.retrieval.EmbeddingClient;
import mn.police.assistant.tools.LawTools;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The whole chat path — Spring AI's OpenAI client, real tool calling, the
 * per-request ledger, validation, the HTTP endpoints — against the loaded
 * database, with a scripted stand-in for the model server. The script makes
 * the same three moves a model would (search, then penalty + deadlines, then
 * the JSON answer), building the answer from the tool results it was sent,
 * so the test controls exactly what the "model" copies correctly or not.
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChatFlowDbTest {

    static final ObjectMapper M = new ObjectMapper();
    static final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    /** Turns the faithful answer into whatever this test wants the model to say. */
    static volatile UnaryOperator<ObjectNode> distort = a -> a;
    static volatile String wrapper = "%s";
    /** Why the stand-in says it stopped writing the answer. */
    static volatile String finish = "stop";
    static final HttpServer llm = startStub();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> System.getenv("IT_DB_URL"));
        // As the backend's role (007_app_role.sql): the owner login, a
        // superuser in the compose db, switches each connection to it.
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("IT_DB_USER", "traffic"));
        r.add("spring.datasource.password", () -> System.getenv().getOrDefault("IT_DB_PASSWORD", "traffic"));
        r.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION AUTHORIZATION traffic_app");
        r.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + llm.getAddress().getPort());
        r.add("app.review.gate", () -> "false");
        r.add("app.pii.key", () -> LOG_KEY);
        r.add("app.pii.key-id", () -> LOG_KEY_ID);
    }

    /** The question log's key for this class; its rows are deleted after it. */
    static final String LOG_KEY = java.util.Base64.getEncoder().encodeToString("chat-flow-db-test key, 32 bytes!".getBytes());
    static final String LOG_KEY_ID = "t_chatflow";
    static JdbcClient owner() {
        return JdbcClient.create(new DriverManagerDataSource(System.getenv("IT_DB_URL"),
                System.getenv().getOrDefault("IT_DB_USER", "traffic"), System.getenv().getOrDefault("IT_DB_PASSWORD", "traffic")));
    }

    @MockitoBean
    EmbeddingClient embeddings;

    @Autowired
    ChatService chat;

    @Autowired
    TestRestTemplate http;

    @BeforeEach
    void reset() {
        requests.clear();
        distort = a -> a;
        wrapper = "%s";
        finish = "stop";
        // A fixed unit vector: the dense arm returns something, the lexical
        // arm does the work. Retrieval quality is not under test here.
        float[] v = new float[1024];
        java.util.Arrays.fill(v, (float) (1 / Math.sqrt(1024)));
        when(embeddings.embedQuery(anyString())).thenReturn(toLiteral(v));
    }

    @AfterAll
    static void stop() { llm.stop(0); }

    @Test
    void faithfulAnswerPassesWithTheToolsNumbers() {
        AnswerContract a = chat.answer("Согтуу жолоодоод баригдсан. {x} Хэд вэ?");

        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);
        assertThat(a.penalty().unitsMax()).isEqualTo(400);
        assertThat(a.penalty().licenceMonthsMax()).isEqualTo(12);
        assertThat(a.penalty().detentionDaysMax()).isEqualTo(30);
        assertThat(a.deadlines()).isNotEmpty();
        assertThat(a.disclaimer()).isEqualTo(LawTools.DISCLAIMER_MN);

        // Three model calls: search, penalty + deadlines, answer.
        assertThat(requests).hasSize(3);
        JsonNode first = requests.get(0);
        String user = userText(first);
        // User input with braces reaches the model verbatim: no template rendering.
        assertThat(user).contains("{x}").contains("JSON");
        assertThat(systemText(first)).endsWith("/no_think");
        // Every round carries the limit on how much the model may write.
        assertThat(requests).allSatisfy(r -> assertThat(r.path("max_tokens").asInt()).isEqualTo(3072));
        // ToolContext is injected by Spring AI, never offered to the model.
        assertThat(first.get("tools").toString())
                .contains("calculatePenalty").doesNotContain("toolContext").doesNotContain("ToolContext");
    }

    @Test
    void reasoningBlockAndFenceAroundTheJsonAreTolerated() {
        wrapper = "<think>\n\n</think>\n\n```json\n%s\n```";
        assertThat(chat.answer("Согтуу жолоодсон").confidence()).isEqualTo(Confidence.MEDIUM);
    }

    @Test
    void modelThatInflatesTheFineIsRefused() {
        distort = a -> {
            ((ObjectNode) a.get("penalty")).put("unitsMax", 500).put("mntMax", 500_000);
            return a;
        };
        AnswerContract a = chat.answer("Согтуу жолоодсон");
        assertThat(a.confidence()).isEqualTo(Confidence.INSUFFICIENT);
        assertThat(a.penalty()).isNull();
    }

    @Test
    void modelThatQuotesAFeeNoToolReturnedIsRefused() {
        distort = a -> {
            ((ObjectNode) a.get("options").get(0)).put("costMn", "Улсын тэмдэгтийн хураамж 70 200 төгрөг");
            return a;
        };
        assertThat(chat.answer("Согтуу жолоодсон").confidence()).isEqualTo(Confidence.INSUFFICIENT);
    }

    @Test
    void anAnswerCutAtTheTokenLimitIsRefusedEvenWhenItParses() {
        // The faithful answer, whole, but the server says it ran out of tokens.
        finish = "length";
        AnswerContract a = chat.answer("Согтуу жолоодсон");
        assertThat(a.confidence()).isEqualTo(Confidence.INSUFFICIENT);
        assertThat(a.penalty()).isNull();
    }

    @Test
    void modelThatCitesAnUnretrievedArticleIsRefused() {
        distort = a -> {
            ((ObjectNode) a.get("citations").get(0)).put("chunkId", "zorchil:14.8");
            return a;
        };
        assertThat(chat.answer("Согтуу жолоодсон").confidence()).isEqualTo(Confidence.INSUFFICIENT);
    }

    @Test
    void streamEmitsProgressThenOnlyTheValidatedAnswer() {
        List<ChatService.ChatEvent> events = chat.events("Согтуу жолоодсон").collectList().block();
        assertThat(events).isNotNull();
        assertThat(events.get(events.size() - 1).type()).isEqualTo("answer");
        assertThat(events.subList(0, events.size() - 1))
                .allSatisfy(e -> assertThat(e.type()).isEqualTo("progress"))
                .extracting(ChatService.ChatEvent::step)
                .contains(ToolLedger.Step.SEARCH.mn, ToolLedger.Step.PENALTY.mn,
                        ToolLedger.Step.CHECKING.mn);
    }

    @Test
    void httpEndpoints() {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        var body = new HttpEntity<>(Map.of("text", "Согтуу жолоодсон"), headers);

        var json = http.postForEntity("/api/chat", body, Map.class);
        assertThat(json.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json.getBody()).containsEntry("confidence", "MEDIUM");

        var sse = http.postForEntity("/api/chat/stream", body, String.class);
        assertThat(sse.getBody()).contains("event:progress").contains("event:answer");

        var empty = http.postForEntity("/api/chat", new HttpEntity<>(Map.of("text", " "), headers), String.class);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    /** Rows this class's key wrote, read as the owner: the backend's role cannot read them back. */
    static List<Map<String, Object>> logged() {
        return owner().sql("SELECT * FROM qa_log WHERE key_id = :k ORDER BY id").param("k", LOG_KEY_ID)
                .query().listOfRows();
    }

    @AfterAll
    static void deleteLoggedQuestions() {
        owner().sql("DELETE FROM qa_log WHERE key_id = :k").param("k", LOG_KEY_ID).update();
    }

    @Test
    void everyAnswerIsLoggedEncryptedAndARefusalIsMarked() {
        int before = logged().size();
        String question = "УБА-1234 дугаартай машинаар согтуу жолоодсон";
        http.postForEntity("/api/chat", new HttpEntity<>(Map.of("text", question), jsonHeaders()), Map.class);
        distort = a -> {
            ((ObjectNode) a.get("citations").get(0)).put("chunkId", "zorchil:14.8");
            return a;
        };
        chat.answer("Согтуу жолоодсон");

        List<Map<String, Object>> rows = logged();
        assertThat(rows).hasSize(before + 2);
        Map<String, Object> served = rows.get(rows.size() - 2), refused = rows.get(rows.size() - 1);
        PiiCipher cipher = PiiCipher.fromBase64(LOG_KEY_ID, LOG_KEY);

        assertThat(cipher.decrypt((byte[]) served.get("question_enc"), "qa_log.question")).isEqualTo(question);
        assertThat(new String((byte[]) served.get("question_enc"), java.nio.charset.StandardCharsets.UTF_8))
                .doesNotContain("УБА-1234");
        assertThat(cipher.decrypt((byte[]) served.get("answer_enc"), "qa_log.answer")).contains("\"MEDIUM\"");
        assertThat(served.get("grounded")).isEqualTo(true);
        assertThat(served.get("refused")).isEqualTo(false);
        assertThat(served.get("confidence")).isEqualTo("MEDIUM");
        assertThat(served.get("client_hash")).as("over HTTP: a keyed hash of the address").isNotNull()
                .isNotEqualTo("127.0.0.1");
        assertThat(served.get("cited_ids").toString()).contains("zorchil:");

        assertThat(refused.get("refused")).isEqualTo(true);
        assertThat(refused.get("grounded")).isEqualTo(false);
        assertThat(refused.get("confidence")).isEqualTo("INSUFFICIENT");
        assertThat(refused.get("client_hash")).as("no address outside a request").isNull();
    }

    static HttpHeaders jsonHeaders() {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    // ------------------------------------------------------------------ stub

    static HttpServer startStub() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/v1/chat/completions", ex -> {
                JsonNode req = M.readTree(ex.getRequestBody());
                requests.add(req);
                byte[] out = M.writeValueAsBytes(reply(req));
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, out.length);
                ex.getResponseBody().write(out);
                ex.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static ObjectNode reply(JsonNode req) throws IOException {
        long toolMessages = 0;
        for (JsonNode m : req.get("messages")) if ("tool".equals(m.path("role").asText())) toolMessages++;
        if (toolMessages == 0) {
            return toolCalls(call("call_search", "searchLaw",
                    "{\"query\":\"согтуурсан үедээ тээврийн хэрэгсэл жолоодсон\"}"));
        }
        if (toolMessages == 1) {
            return toolCalls(
                    call("call_pen", "calculatePenalty",
                            "{\"law\":\"zorchil\",\"article\":\"14.7\",\"subject\":\"individual\",\"part\":\"5\"}"),
                    call("call_dl", "getDeadlines", "{\"kind\":\"appeal\"}"));
        }
        ObjectNode answer = distort.apply(faithfulAnswer(req));
        return message(String.format(wrapper, M.writeValueAsString(answer)));
    }

    /** What a model that copies correctly would write. */
    static ObjectNode faithfulAnswer(JsonNode req) throws IOException {
        JsonNode hits = toolResult(req, "call_search");
        JsonNode penalty = toolResult(req, "call_pen");
        JsonNode deadlines = toolResult(req, "call_dl");
        String chunk = hits.get(0).get("chunkId").asText();
        JsonNode appeal = deadlines.get(0);

        ObjectNode a = M.createObjectNode();
        a.put("situationSummary", "Та согтуугаар тээврийн хэрэгсэл жолоодсон гэж ойлголоо.");
        a.putArray("immediateSteps").add("Тээврийн хэрэгсэл бүү жолоодоорой.");
        ObjectNode opt = a.putArray("options").addObject();
        opt.put("labelMn", "Гомдол гаргах");
        opt.put("descriptionMn", "Шийтгэлийг эсэргүүцэж гомдол гаргах боломжтой.");
        opt.put("costMn", "Ажлын " + appeal.get("value").asInt() + " өдрийн дотор");
        opt.put("deadlineId", appeal.get("id").asLong());
        opt.putArray("citationChunkIds").add(appeal.get("chunkId").asText());
        a.set("penalty", penalty);
        a.putArray("deadlines").add(appeal);
        ObjectNode c = a.putArray("citations").addObject();
        c.put("chunkId", chunk);
        c.put("lawId", "zorchil");
        c.put("article", "14.7");
        c.put("quote", "…");
        c.put("whyRelevant", "…");
        a.put("confidence", "MEDIUM");
        a.putNull("escalation");
        a.put("disclaimer", "загвар өөрөө бичсэн текст");
        return a;
    }

    static JsonNode toolResult(JsonNode req, String callId) throws IOException {
        for (JsonNode m : req.get("messages")) {
            if (callId.equals(m.path("tool_call_id").asText())) return M.readTree(m.get("content").asText());
        }
        throw new AssertionError("no tool result for " + callId);
    }

    static ObjectNode call(String id, String name, String args) {
        ObjectNode c = M.createObjectNode().put("id", id).put("type", "function");
        c.putObject("function").put("name", name).put("arguments", args);
        return c;
    }

    static ObjectNode toolCalls(ObjectNode... calls) {
        ObjectNode r = envelope("tool_calls");
        ObjectNode msg = (ObjectNode) r.get("choices").get(0).get("message");
        msg.putNull("content");
        ArrayNode tc = msg.putArray("tool_calls");
        for (ObjectNode c : calls) tc.add(c);
        return r;
    }

    static ObjectNode message(String content) {
        ObjectNode r = envelope(finish);
        ((ObjectNode) r.get("choices").get(0).get("message")).put("content", content);
        return r;
    }

    static ObjectNode envelope(String finish) {
        ObjectNode r = M.createObjectNode().put("id", "stub").put("object", "chat.completion")
                .put("created", 0).put("model", "stub");
        ObjectNode ch = r.putArray("choices").addObject().put("index", 0).put("finish_reason", finish);
        ch.putObject("message").put("role", "assistant");
        r.putObject("usage").put("prompt_tokens", 1).put("completion_tokens", 1).put("total_tokens", 2);
        return r;
    }

    static String userText(JsonNode req) { return roleText(req, "user"); }

    static String systemText(JsonNode req) { return roleText(req, "system"); }

    static String roleText(JsonNode req, String role) {
        for (JsonNode m : req.get("messages")) {
            if (role.equals(m.path("role").asText())) {
                JsonNode c = m.get("content");
                return c.isTextual() ? c.asText() : c.toString();
            }
        }
        return "";
    }

    static String toLiteral(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) sb.append(i > 0 ? "," : "").append(v[i]);
        return sb.append(']').toString();
    }
}
