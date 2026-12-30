package mn.police.assistant.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import mn.police.assistant.chat.AnswerContract.Confidence;
import mn.police.assistant.faq.FaqService;
import mn.police.assistant.pii.PiiCipher;
import mn.police.assistant.retrieval.EmbeddingClient;
import mn.police.assistant.retrieval.LawWords;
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
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
 * database, with a scripted stand-in for the model server. The service has
 * searched with the question before the first round (ChatService.conversation);
 * the script then makes the moves a model would (the article, its penalty and
 * the deadlines, then the JSON answer; a search of its own first, when the
 * service's failed), building the answer from the tool results it was sent,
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

    /** No reviewed answer unless a test sets one (FaqDbTest tests them): empty by default. */
    @MockitoBean
    FaqService faqs;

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
        when(embeddings.embedQuery(anyString())).thenReturn(toLiteral(unit()));
    }

    static float[] unit() {
        float[] v = new float[1024];
        java.util.Arrays.fill(v, (float) (1 / Math.sqrt(1024)));
        return v;
    }

    @AfterAll
    static void stop() { llm.stop(0); }

    @Test
    void faithfulAnswerPassesWithTheToolsNumbers() throws IOException {
        AnswerContract a = chat.answer("Согтуу жолоодоод баригдсан. {x} Хэд вэ?");

        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);
        // The model wrote neither: the service took them from the tools.
        assertThat(a.penalty().unitsMax()).isEqualTo(400);
        assertThat(a.penalty().licenceMonthsMax()).isEqualTo(12);
        assertThat(a.penalty().detentionDaysMax()).isEqualTo(30);
        assertThat(a.deadlines()).isNotEmpty();
        assertThat(a.deadlines().get(0).id()).as("the deadline the option links").isEqualTo(a.options().get(0).deadlineId());
        assertThat(a.disclaimer()).isEqualTo(LawTools.DISCLAIMER_MN);

        // Two model calls: article + penalty + deadlines, answer. The search
        // was the service's, with the question, before the first.
        assertThat(requests).hasSize(2);
        JsonNode first = requests.get(0);
        // User input with braces reaches the model verbatim: no template
        // rendering. It is the question alone: the format, the same for every
        // question, is in the system prompt, which the model server reads once.
        assertThat(userText(first)).isEqualTo("Согтуу жолоодоод баригдсан. {x} Хэд вэ?");
        // Then the service's search, as a call the model made: the question
        // itself as the query, and what it returned.
        // A result for each of its calls: the search, and the deadlines and
        // fines of what it found.
        JsonNode messages = first.get("messages");
        List<String> roles = new java.util.ArrayList<>();
        messages.forEach(m -> roles.add(m.path("role").asText()));
        List<String> expected = new java.util.ArrayList<>(List.of("system", "user", "assistant"));
        messages.get(2).get("tool_calls").forEach(c -> expected.add("tool"));
        assertThat(roles).isEqualTo(expected);
        JsonNode searched = messages.get(2).get("tool_calls").get(0);
        assertThat(searched.get("id").asText()).isEqualTo(ChatService.QUESTION_SEARCH);
        assertThat(searched.get("function").get("name").asText()).isEqualTo("searchLaw");
        assertThat(M.readTree(searched.get("function").get("arguments").asText()).get("query").asText())
                .isEqualTo("Согтуу жолоодоод баригдсан. {x} Хэд вэ?");
        assertThat(toolResult(first, ChatService.QUESTION_SEARCH)).isNotEmpty();
        // Shown the law with its amounts hidden, in every round: a fine is
        // calculatePenalty's (LawTools.forModel). The page is shown it as it is.
        int hidden = 0;
        for (JsonNode req : requests) {
            for (JsonNode m : req.get("messages")) {
                if (!"tool".equals(m.path("role").asText())) continue;
                JsonNode result = M.readTree(m.get("content").asText());
                if (!result.isArray()) continue;
                for (JsonNode h : result) {
                    if (!h.has("text")) continue;
                    String text = h.get("text").asText();
                    assertThat(NumberWords.figures(text)).as(h.path("chunkId").asText())
                            .allMatch(f -> f.kind() == NumberWords.Kind.DURATION);
                    if (text.contains(NumberWords.HIDDEN + " нэгж")) hidden++;
                }
            }
        }
        assertThat(hidden).as("hits whose amount was hidden").isPositive();
        assertThat(systemText(first)).contains(ChatService.FORMAT).endsWith("/no_think");
        // Every round starts with the same system prompt, whatever the question.
        assertThat(requests).extracting(ChatFlowDbTest::systemText).containsOnly(systemText(first));
        // Every round carries the limit on how much the model may write.
        assertThat(requests).allSatisfy(r -> assertThat(r.path("max_tokens").asInt()).isEqualTo(3072));
        // Not held to the schema but on the profile "ollama" (AnswerLimitsFlowDbTest).
        assertThat(requests).allSatisfy(r -> assertThat(r.has("response_format")).isFalse());
        // ToolContext is injected by Spring AI, never offered to the model.
        assertThat(first.get("tools").toString())
                .contains("calculatePenalty").doesNotContain("toolContext").doesNotContain("ToolContext");
    }

    @Test
    void aHitIsCitedByThePartsItShowsAndACitationShowsThePartNamed() throws IOException {
        AnswerContract a = chat.answer("Согтуу жолоодсон");

        // What the model was handed: a hit that holds several parts is cited
        // from the first number to the last one in the text it was shown
        // (from its own first part, or from where its excerpt starts); one
        // part with its items, by that part.
        JsonNode hits = hits(requests.get(1));
        assertThat(hits).isNotEmpty();
        int ranges = 0;
        for (JsonNode h : hits) {
            String id = h.get("chunkId").asText(), citation = h.get("citation").asText();
            List<String> numbers = mn.police.assistant.retrieval.Chunk.numbersIn(h.get("text").asText());
            if (!id.contains(":p") || !citation.contains("дахь хэсэг") || numbers.size() < 2) continue;
            String first = numbers.get(0), last = numbers.get(numbers.size() - 1);
            assertThat(citation).as(id).endsWith(
                    (last.startsWith(first + ".") ? first : first + "–" + last) + " дахь хэсэг");
            ranges++;
        }
        assertThat(ranges).as("hits holding several parts").isPositive();
        // The stand-in named the last part of the hit it cites (second): its words are shown.
        AnswerContract.Citation c = a.citations().get(1);
        assertThat(c.chunkId()).isEqualTo(hits.get(0).get("chunkId").asText());
        List<String> parts = mn.police.assistant.retrieval.Chunk.numbersIn(hits.get(0).get("text").asText());
        assertThat(parts).isNotEmpty();
        assertThat(c.part()).isEqualTo(parts.get(parts.size() - 1));
        assertThat(c.quote()).startsWith(c.part() + ".");
    }

    @Test
    void whenTheSearchWithTheQuestionFailsTheModelSearches() throws IOException {
        // The embedding server down for the service's search, back for the model's.
        when(embeddings.embedQuery(anyString()))
                .thenThrow(new IllegalStateException("embedding server down"))
                .thenReturn(toLiteral(unit()));
        AnswerContract a = chat.answer("Согтуу жолоодсон");

        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);
        // The question alone, then the model's own search: three calls.
        assertThat(requests).hasSize(3);
        assertThat(requests.get(0).get("messages")).extracting(m -> m.path("role").asText())
                .containsExactly("system", "user");
        assertThat(toolResult(requests.get(1), "call_search")).isNotEmpty();
    }

    @Test
    void reasoningBlockAndFenceAroundTheJsonAreTolerated() {
        wrapper = "<think>\n\n</think>\n\n```json\n%s\n```";
        assertThat(chat.answer("Согтуу жолоодсон").confidence()).isEqualTo(Confidence.MEDIUM);
    }

    @Test
    void theAnswerIsShownAsItIsWrittenThenTheValidatedOneTakesItsPlace() {
        List<ChatService.ChatEvent> events = new CopyOnWriteArrayList<>();
        AnswerContract a = chat.answer("Согтуу жолоодсон", null, events::add);
        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);

        List<String> seen = events.stream().map(e -> e.type().equals("progress") ? e.step() : e.type()).toList();
        int writing = seen.indexOf(ToolLedger.Step.WRITING.mn);
        int firstDraft = seen.indexOf("draft");
        int lastDraft = seen.lastIndexOf("draft");
        int checking = seen.indexOf(ToolLedger.Step.CHECKING.mn);
        assertThat(firstDraft).as("a draft while the model writes").isPositive();
        assertThat(writing).isBetween(0, firstDraft);
        assertThat(lastDraft).isLessThan(checking);
        // The last draft is what the stand-in wrote, word for word; the
        // validated answer then comes in its place.
        AnswerDraft.Draft last = events.get(lastDraft).draft();
        assertThat(last.situationSummary()).isEqualTo(a.situationSummary());
        assertThat(last.immediateSteps()).isEqualTo(a.immediateSteps());
        assertThat(last.options()).extracting(AnswerDraft.OptionDraft::labelMn)
                .containsExactlyElementsOf(a.options().stream().map(AnswerContract.Option::labelMn).toList());
    }

    @Test
    void aFigureNoToolReturnedIsInNoDraft() {
        // As the 4B wrote it (2026-12-25): 400 төгрөг for 400 units.
        distort = a -> a.put("situationSummary",
                "Согтуугаар жолоодсон бол 400 төгрөгөөр торгож, жолоодох эрхийг нэг жилээр хасна.");
        List<ChatService.ChatEvent> events = new CopyOnWriteArrayList<>();
        AnswerContract a = chat.answer("Согтуу жолоодсон", null, events::add);

        assertThat(a.confidence()).isEqualTo(Confidence.INSUFFICIENT);
        List<AnswerDraft.Draft> drafts = events.stream().filter(e -> e.type().equals("draft"))
                .map(ChatService.ChatEvent::draft).toList();
        assertThat(drafts).allSatisfy(d -> assertThat(String.valueOf(d.situationSummary())).doesNotContain("400"));
    }

    @Test
    void aFineTheModelWritesInThePenaltyFieldIsNotWhatIsShown() {
        // Not asked for it any more, a model may still write one.
        distort = a -> {
            a.putObject("penalty").put("unitsMin", 500).put("unitsMax", 500).put("mntMax", 500_000);
            return a;
        };
        AnswerContract a = chat.answer("Согтуу жолоодсон");
        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);
        assertThat(a.penalty().unitsMax()).isEqualTo(400);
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
    void streamEmitsProgressWhatTheSearchFoundAndDraftsThenTheValidatedAnswer() {
        List<ChatService.ChatEvent> events = chat.events("Согтуу жолоодсон").collectList().block();
        assertThat(events).isNotNull();
        assertThat(events.get(events.size() - 1).type()).isEqualTo("answer");
        List<ChatService.ChatEvent> before = events.subList(0, events.size() - 1);
        assertThat(before).extracting(ChatService.ChatEvent::type).containsOnly("progress", "found", "draft");
        // A draft carries the prose only: none of the answer's figures,
        // citations or confidence, which come with the answer.
        assertThat(before).filteredOn(e -> e.type().equals("draft"))
                .isNotEmpty().allSatisfy(e -> assertThat(e.answer()).isNull());
        assertThat(before).filteredOn(e -> e.type().equals("progress"))
                .extracting(ChatService.ChatEvent::step)
                .contains(ToolLedger.Step.SEARCH.mn, ToolLedger.Step.PENALTY.mn,
                        ToolLedger.Step.WRITING.mn, ToolLedger.Step.CHECKING.mn);
        // What the search with the question found, once, right after the
        // search and before the model's first word: the hits the model got.
        List<String> types = before.stream().map(ChatService.ChatEvent::type).toList();
        assertThat(types.indexOf("found")).isEqualTo(types.indexOf("progress") + 1)
                .isEqualTo(types.lastIndexOf("found"));
        ChatService.ChatEvent found = before.get(types.indexOf("found"));
        assertThat(found.hits()).isNotEmpty().allSatisfy(h -> assertThat(h.text()).isNotBlank());
    }

    @Test
    void aQuestionInLatinLettersOrLowerCaseIsSearchedAsWrittenCyrillic() throws IOException {
        chat.answer("sogtuu joloodson");
        assertThat(searchedFor(requests.get(0))).isEqualTo("Согтуу жолоодсон");
        // The question itself reaches the model as it was typed.
        assertThat(userText(requests.get(0))).isEqualTo("sogtuu joloodson");

        requests.clear();
        chat.answer("согтуу жолоодсон");
        assertThat(searchedFor(requests.get(0))).isEqualTo("Согтуу жолоодсон");
    }

    @Test
    void theDeadlinesOfWhatTheSearchFoundAreLookedUpBeforeTheModelsTurn() throws IOException {
        // A question whose embedding is that of Зөрчил шалган шийдвэрлэх тухай
        // хууль 7.7, the appeal against a penalty: the search (dense only, by
        // default) finds 7.7 first.
        String question = "Торгуулийн шийтгэлд гомдол гаргах хугацаа хэд вэ?";
        when(embeddings.embedQuery(question)).thenReturn(stored("zorchil_shalgan:7.7"));
        AnswerContract a = chat.answer(question);

        JsonNode first = requests.get(0);
        List<String> found = new java.util.ArrayList<>();
        hits(first).forEach(h -> found.add(h.get("chunkId").asText()));
        assertThat(found).as("the search finds an appeal provision").containsAnyOf(
                "zorchil_shalgan:7.7", "zorchil_shalgan:1.12");
        // One call per kind those provisions set, as the model's own, with what getDeadlines returned.
        JsonNode calls = first.get("messages").get(2).get("tool_calls");
        assertThat(calls).extracting(c -> c.get("id").asText())
                .startsWith(ChatService.QUESTION_SEARCH).contains(ChatService.FOUND_DEADLINES + "appeal");
        JsonNode appeal = toolResult(first, ChatService.FOUND_DEADLINES + "appeal");
        assertThat(appeal).isNotEmpty().allSatisfy(d -> assertThat(d.get("kind").asText()).isEqualTo("appeal"));
        assertThat(M.readTree(calls.get(1).get("function").get("arguments").asText()).get("kind").asText())
                .isEqualTo("appeal");
        // The stand-in then asks for the appeal deadlines itself and links one:
        // that one is shown, once.
        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);
        assertThat(a.deadlines()).extracting(AnswerContract.Deadline::kind).containsOnlyOnce("appeal");
    }

    @Test
    void aQuestionWhoseProvisionsSetNoDeadlineGetsNoDeadlineCall() throws IOException {
        // The embedding of Зөрчлийн тухай хууль 14.7 part 5, drunk driving: it
        // sets a fine, not a deadline.
        String question = "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?";
        when(embeddings.embedQuery(question)).thenReturn(stored("zorchil:14.7:p5"));
        // Searched in the law's words as well (LawWords), which are 14.7 part 5's.
        when(embeddings.embedQuery(LawWords.of(question))).thenReturn(stored("zorchil:14.7:p5"));
        chat.answer(question);
        JsonNode first = requests.get(0);
        assertThat(hits(first).get(0).get("chunkId").asText()).isEqualTo("zorchil:14.7:p5");
        JsonNode calls = first.get("messages").get(2).get("tool_calls");
        assertThat(calls).extracting(c -> c.get("id").asText())
                .startsWith(ChatService.QUESTION_SEARCH)
                .noneMatch(id -> id.startsWith(ChatService.FOUND_DEADLINES));
    }

    @Test
    void theFineOfEachPartTheSearchFoundIsLookedUpBeforeTheModelsTurn() throws IOException {
        String question = "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?";
        when(embeddings.embedQuery(question)).thenReturn(stored("zorchil:14.7:p5"));
        // Searched in the law's words as well (LawWords), which are 14.7 part 5's.
        when(embeddings.embedQuery(LawWords.of(question))).thenReturn(stored("zorchil:14.7:p5"));
        chat.answer(question);
        JsonNode first = requests.get(0);
        JsonNode calls = first.get("messages").get(2).get("tool_calls");
        // The first hit shows one part, 5: its fine is asked for, as an
        // individual. Other parts of 14.7 found with it get calls of their own.
        JsonNode fine = null;
        List<String> asked = new java.util.ArrayList<>();
        for (JsonNode c : calls) {
            if (!c.get("id").asText().startsWith(ChatService.FOUND_PENALTY)) continue;
            assertThat(c.get("function").get("name").asText()).isEqualTo("calculatePenalty");
            JsonNode args = M.readTree(c.get("function").get("arguments").asText());
            assertThat(args.get("subject").asText()).isEqualTo("individual");
            String key = args.get("law").asText() + " " + args.get("article").asText() + " " + args.get("part").asText();
            assertThat(asked).as("asked once").doesNotContain(key);
            asked.add(key);
            if (key.equals("zorchil 14.7 5")) fine = toolResult(first, c.get("id").asText());
        }
        assertThat(fine).as("the fine of 14.7 part 5, among " + asked).isNotNull();
        assertThat(asked).as("the fines of the first hits that have one").hasSizeBetween(1, ChatService.FOUND_FINES);
        // As the table holds it: 400 units, a year's licence, or 7 to 30 days.
        assertThat(fine.get("unitsMax").asInt()).isEqualTo(400);
        assertThat(fine.get("licenceMonthsMax").asInt()).isEqualTo(12);
        assertThat(fine.get("detentionDaysMax").asInt()).isEqualTo(30);
        // Every call the service made has a result: the model sees no call without one.
        for (JsonNode c : calls) assertThat(toolResultOrNull(first, c.get("id").asText())).as(c.get("id").asText()).isNotNull();
    }

    /** A chunk's stored embedding: a question asked as if it were that provision. */
    static String stored(String chunkId) {
        return owner().sql("SELECT embedding::text FROM chunk WHERE chunk_id = :id")
                .param("id", chunkId).query(String.class).single();
    }

    static String searchedFor(JsonNode req) throws IOException {
        JsonNode call = req.get("messages").get(2).get("tool_calls").get(0);
        return M.readTree(call.get("function").get("arguments").asText()).get("query").asText();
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
        assertThat(sse.getBody()).contains("event:progress").contains("event:found")
                .contains("\"hits\":[{\"chunkId\"").contains("event:answer");
        // The draft as the page reads it: the prose, nothing else.
        assertThat(sse.getBody()).contains("event:draft")
                .contains("data:{\"situationSummary\":\"Та согтуугаар")
                .contains("\"immediateSteps\":[").contains("\"options\":[{\"labelMn\":");
        assertThat(sse.getBody().indexOf("event:draft")).isLessThan(sse.getBody().indexOf("event:answer"));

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

        assertThat(served.get("refusal_reason")).isNull();

        assertThat(refused.get("refused")).isEqualTo(true);
        assertThat(refused.get("grounded")).isEqualTo(false);
        assertThat(refused.get("confidence")).isEqualTo("INSUFFICIENT");
        // Why, as the validator put it: kept in the clear, for the admin site.
        assertThat(refused.get("refusal_reason")).isEqualTo("citation to a chunk no tool returned: zorchil:14.8");
        assertThat(refused.get("client_hash")).as("no address outside a request").isNull();
    }

    static final AnswerContract REVIEWED = new AnswerContract("Б ангиллын үнэмлэхээр суудлын автомашин жолоодно.",
            List.of(), List.of(), null, List.of(),
            List.of(new AnswerContract.Citation("durem:2.1", "durem", "2.1", null, "2.1. …", null)),
            Confidence.HIGH, null, LawTools.DISCLAIMER_MN,
            new AnswerContract.Reviewed(77, "Б ангиллын үнэмлэхээр юу жолоодох вэ?",
                    java.time.OffsetDateTime.parse("2026-12-24T09:00:00+08:00")));

    @Test
    void aReviewedAnswerIsServedAtOnceWithoutTheSearchOrTheModel() {
        when(faqs.consult(anyString())).thenReturn(java.util.Optional.<FaqService.Found>of(
                new FaqService.Served(REVIEWED, 77, 0.95, List.of("durem:2.1"))));
        int before = logged().size();

        var sse = http.postForEntity("/api/chat/stream",
                new HttpEntity<>(Map.of("text", "B ангиллын үнэмлэхээр юу жолоодох вэ?"), jsonHeaders()), String.class);

        assertThat(requests).as("no model").isEmpty();
        // Nothing to wait for: no steps, nothing found, the answer.
        assertThat(sse.getBody()).doesNotContain("event:progress").doesNotContain("event:found")
                .contains("event:answer").contains("\"reviewed\":{\"faqId\":77");
        List<Map<String, Object>> rows = logged();
        assertThat(rows).hasSize(before + 1);
        Map<String, Object> row = rows.get(rows.size() - 1);
        assertThat(row.get("model")).isEqualTo("faq:77");
        assertThat(row.get("refused")).isEqualTo(false);
        assertThat(row.get("confidence")).isEqualTo("HIGH");
        assertThat(row.get("cited_ids").toString()).contains("durem:2.1");
    }

    @Test
    void aReviewedAnswerOnlyNearIsOfferedFirstAndTheModelAnswersMeanwhile() {
        when(faqs.consult(anyString())).thenReturn(java.util.Optional.<FaqService.Found>of(
                new FaqService.Offered(77, "Б ангиллын үнэмлэхээр юу жолоодох вэ?", 0.85)));

        String body = http.postForEntity("/api/chat/stream",
                new HttpEntity<>(Map.of("text", "Согтуу жолоодсон"), jsonHeaders()), String.class).getBody();

        // The question offered, not how near it is: that is the reader's to judge.
        assertThat(body).contains("event:offer")
                .contains("data:{\"faqId\":77,\"question\":\"Б ангиллын үнэмлэхээр юу жолоодох вэ?\"}")
                .doesNotContain("similarity");
        assertThat(body.indexOf("event:offer")).as("before anything else").isLessThan(body.indexOf("event:progress"));
        assertThat(requests).as("the model answers as before").isNotEmpty();
        assertThat(body).contains("event:draft").contains("event:answer").contains("\"confidence\":\"MEDIUM\"");
    }

    @Test
    void aReviewedAnswerTakenIsServedAndLoggedAsTaken() {
        String asked = "Согтуу жолоодсон";
        when(faqs.taken(asked, 77L)).thenReturn(java.util.Optional.of(
                new FaqService.Served(REVIEWED, 77, 0.85, List.of("durem:2.1"))));
        int before = logged().size();

        var taken = http.postForEntity("/api/chat/reviewed",
                new HttpEntity<>(Map.of("text", asked, "faqId", 77), jsonHeaders()), Map.class);

        assertThat(taken.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(taken.getBody()).containsEntry("confidence", "HIGH");
        assertThat(taken.getBody().get("reviewed").toString()).contains("faqId=77");
        assertThat(requests).as("no model").isEmpty();
        List<Map<String, Object>> rows = logged();
        assertThat(rows).hasSize(before + 1);
        Map<String, Object> row = rows.get(rows.size() - 1);
        // Asked one way, taken as another's answer: for staff to add as a wording.
        assertThat(row.get("model")).isEqualTo("faq-taken:77");
        assertThat(PiiCipher.fromBase64(LOG_KEY_ID, LOG_KEY).decrypt((byte[]) row.get("question_enc"), "qa_log.question"))
                .isEqualTo(asked);
        assertThat(row.get("cited_ids").toString()).contains("durem:2.1");

        // Not what the question is offered now: the page says so, nothing is logged.
        var gone = http.postForEntity("/api/chat/reviewed",
                new HttpEntity<>(Map.of("text", asked, "faqId", 78), jsonHeaders()), Map.class);
        assertThat(gone.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(gone.getBody()).containsEntry("message", ChatController.GONE);
        assertThat(logged()).hasSize(before + 1);

        var noId = http.postForEntity("/api/chat/reviewed",
                new HttpEntity<>(Map.of("text", asked), jsonHeaders()), String.class);
        assertThat(noId.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // The embedding server down: not now, rather than not this one.
        when(faqs.taken(anyString(), org.mockito.ArgumentMatchers.eq(79L))).thenThrow(new IllegalStateException("down"));
        var down = http.postForEntity("/api/chat/reviewed",
                new HttpEntity<>(Map.of("text", asked, "faqId", 79), jsonHeaders()), Map.class);
        assertThat(down.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(down.getBody()).containsKey("message");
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
                respond(ex, req, reply(req));
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Characters of the content per streamed piece: a few tokens, as a server sends them. */
    static final int PIECE = 24;

    /**
     * The reply as a server sends it: whole, or, asked to stream, as
     * server-sent chunks, the content in pieces and the tool calls in one,
     * then the finish reason and [DONE]. Each reply has an id of its own, as
     * each round of a server's does.
     */
    static void respond(HttpExchange ex, JsonNode req, ObjectNode reply) throws IOException {
        respond(ex, req, reply, 0, null);
    }

    /**
     * As {@link #respond(HttpExchange, JsonNode, ObjectNode)}, with {@code pauseMs}
     * between two pieces of the content, as a slow server writes, and the
     * pieces sent counted in {@code sent}. A client that goes away stops the
     * pieces: the write fails.
     */
    static void respond(HttpExchange ex, JsonNode req, ObjectNode reply, long pauseMs,
                        java.util.concurrent.atomic.AtomicInteger sent) throws IOException {
        if (!req.path("stream").asBoolean(false)) {
            byte[] out = M.writeValueAsBytes(reply);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
            return;
        }
        ex.getResponseHeaders().add("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, 0);
        try (OutputStream out = ex.getResponseBody()) {
            JsonNode choice = reply.get("choices").get(0);
            JsonNode message = choice.get("message");
            String id = "stub-" + java.util.UUID.randomUUID();
            JsonNode content = message.get("content");
            if (content != null && content.isTextual()) {
                String text = content.asText();
                for (int i = 0; i < text.length(); i += PIECE) {
                    ObjectNode delta = M.createObjectNode();
                    if (i == 0) delta.put("role", "assistant");
                    delta.put("content", text.substring(i, Math.min(text.length(), i + PIECE)));
                    chunk(out, id, delta, null);
                    if (sent != null) sent.incrementAndGet();
                    if (pauseMs > 0) {
                        try {
                            Thread.sleep(pauseMs);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            }
            if (message.has("tool_calls")) {
                ObjectNode delta = M.createObjectNode().put("role", "assistant");
                ArrayNode calls = delta.putArray("tool_calls");
                int n = 0;
                for (JsonNode c : message.get("tool_calls")) calls.add(((ObjectNode) c.deepCopy()).put("index", n++));
                chunk(out, id, delta, null);
            }
            chunk(out, id, M.createObjectNode(), choice.get("finish_reason").asText());
            out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
        }
        ex.close();
    }

    private static void chunk(OutputStream out, String id, ObjectNode delta, String finish) throws IOException {
        ObjectNode chunk = M.createObjectNode().put("id", id).put("object", "chat.completion.chunk")
                .put("created", 0).put("model", "stub");
        ObjectNode choice = chunk.putArray("choices").addObject().put("index", 0);
        choice.set("delta", delta);
        if (finish == null) choice.putNull("finish_reason");
        else choice.put("finish_reason", finish);
        out.write(("data: " + M.writeValueAsString(chunk) + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    static ObjectNode reply(JsonNode req) throws IOException {
        // The model's own tool results: not the service's search with the
        // question, nor its deadlines and fines for what that search found.
        long own = 0;
        for (JsonNode m : req.get("messages")) {
            String id = m.path("tool_call_id").asText();
            if ("tool".equals(m.path("role").asText()) && !id.equals(ChatService.QUESTION_SEARCH)
                    && !id.startsWith(ChatService.FOUND_DEADLINES) && !id.startsWith(ChatService.FOUND_PENALTY)) own++;
        }
        boolean serviceSearched = toolResultOrNull(req, ChatService.QUESTION_SEARCH) != null;
        // No search yet: the service's failed. The model searches itself.
        if (!serviceSearched && own == 0) {
            return toolCalls(call("call_search", "searchLaw",
                    "{\"query\":\"согтуурсан үедээ тээврийн хэрэгсэл жолоодсон\"}"));
        }
        if (own == (serviceSearched ? 0 : 1)) {
            return toolCalls(
                    call("call_art", "getArticle", "{\"law\":\"zorchil\",\"article\":\"14.7\"}"),
                    call("call_pen", "calculatePenalty",
                            "{\"law\":\"zorchil\",\"article\":\"14.7\",\"subject\":\"individual\",\"part\":\"5\"}"),
                    call("call_dl", "getDeadlines", "{\"kind\":\"appeal\"}"));
        }
        ObjectNode answer = distort.apply(faithfulAnswer(req));
        return message(String.format(wrapper, M.writeValueAsString(answer)));
    }

    /**
     * What a model that copies correctly would write: no penalty or deadlines
     * (ChatService.modelFormat), an option linked to the appeal window by id,
     * and among its citations the article whose penalty it asked for: the
     * service shows a penalty only for a provision the answer cites.
     */
    static ObjectNode faithfulAnswer(JsonNode req) throws IOException {
        JsonNode hits = hits(req);
        JsonNode article = toolResult(req, "call_art");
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
        ArrayNode citations = a.putArray("citations");
        // First the provision the answer is about: the chunk of the article
        // that holds the part whose fine it asked for. The fine shown is that
        // of the first provision cited that has one, for the part cited.
        ObjectNode fined = citations.addObject();
        String ofPart5 = article.get(0).get("chunkId").asText();
        for (JsonNode ch : article) {
            if (mn.police.assistant.retrieval.Chunk.numbersIn(ch.get("text").asText()).contains("5")) {
                ofPart5 = ch.get("chunkId").asText();
                break;
            }
        }
        fined.put("chunkId", ofPart5);
        fined.put("part", "5");
        fined.put("whyRelevant", "Согтуугаар жолоодсон тохиолдол.");
        // Then the first hit, by the last part or item in its text: not the chunk's first.
        ObjectNode c = citations.addObject();
        c.put("chunkId", chunk);
        c.put("lawId", "zorchil");
        c.put("article", "14.7");
        List<String> parts = mn.police.assistant.retrieval.Chunk.numbersIn(hits.get(0).get("text").asText());
        if (!parts.isEmpty()) c.put("part", parts.get(parts.size() - 1));
        c.put("quote", "…");
        c.put("whyRelevant", "…");
        a.put("confidence", "MEDIUM");
        a.putNull("escalation");
        a.put("disclaimer", "загвар өөрөө бичсэн текст");
        return a;
    }

    static JsonNode toolResult(JsonNode req, String callId) throws IOException {
        JsonNode r = toolResultOrNull(req, callId);
        if (r == null) throw new AssertionError("no tool result for " + callId);
        return r;
    }

    static JsonNode toolResultOrNull(JsonNode req, String callId) throws IOException {
        for (JsonNode m : req.get("messages")) {
            if (callId.equals(m.path("tool_call_id").asText())) return M.readTree(m.get("content").asText());
        }
        return null;
    }

    /** The search results: the service's, with the question, or the model's own when that failed. */
    static JsonNode hits(JsonNode req) throws IOException {
        JsonNode r = toolResultOrNull(req, ChatService.QUESTION_SEARCH);
        return r != null ? r : toolResult(req, "call_search");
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
