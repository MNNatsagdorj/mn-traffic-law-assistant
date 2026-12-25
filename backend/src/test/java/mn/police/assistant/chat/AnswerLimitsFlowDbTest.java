package mn.police.assistant.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import mn.police.assistant.chat.AnswerContract.Confidence;
import mn.police.assistant.faq.FaqService;
import mn.police.assistant.retrieval.EmbeddingClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The chat path with app.llm.answer-limits on, as on the profile "ollama":
 * every request carries the answer's schema with its limits as
 * response_format, beside the options the configuration sets, and a text the
 * server stopped at its limit is served cut back. The stand-in for the model
 * server is ChatFlowDbTest's, which makes the same moves; it does not itself
 * hold its output to the schema.
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
@SpringBootTest
class AnswerLimitsFlowDbTest {

    static final ObjectMapper M = new ObjectMapper();
    static final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    /** Turns ChatFlowDbTest's faithful answer into what this test wants written. */
    static volatile UnaryOperator<ObjectNode> written = a -> a;
    /** Between two streamed pieces of the answer: 0, or a slow server. */
    static volatile long pauseMs = 0;
    /** The pieces of the answer sent, and how many it has. */
    static final AtomicInteger sent = new AtomicInteger();
    static final AtomicInteger pieces = new AtomicInteger();
    static final HttpServer llm = start();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> System.getenv("IT_DB_URL"));
        r.add("spring.datasource.username", () -> System.getenv().getOrDefault("IT_DB_USER", "traffic"));
        r.add("spring.datasource.password", () -> System.getenv().getOrDefault("IT_DB_PASSWORD", "traffic"));
        r.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION AUTHORIZATION traffic_app");
        r.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + llm.getAddress().getPort());
        r.add("app.review.gate", () -> "false");
        r.add("app.pii.key", () -> ChatFlowDbTest.LOG_KEY);
        r.add("app.pii.key-id", () -> ChatFlowDbTest.LOG_KEY_ID);
        r.add("app.llm.answer-limits", () -> "true");
    }

    @MockitoBean
    EmbeddingClient embeddings;

    @MockitoBean
    FaqService faqs;

    @Autowired
    ChatService chat;

    @BeforeEach
    void reset() {
        requests.clear();
        written = a -> a;
        pauseMs = 0;
        sent.set(0);
        pieces.set(0);
        when(embeddings.embedQuery(anyString())).thenReturn(ChatFlowDbTest.toLiteral(ChatFlowDbTest.unit()));
    }

    @AfterAll
    static void stop() {
        llm.stop(0);
        ChatFlowDbTest.deleteLoggedQuestions();
    }

    @Test
    void everyRequestCarriesTheSchemaWithItsLimitsBesideTheConfiguredOptions() {
        AnswerContract a = chat.answer("Согтуу жолоодсон");
        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);

        assertThat(requests).isNotEmpty().allSatisfy(r -> {
            JsonNode format = r.path("response_format");
            assertThat(format.path("type").asText()).isEqualTo("json_schema");
            JsonNode schema = format.path("json_schema").path("schema");
            assertThat(schema.at("/properties/situationSummary/maxLength").asInt()).isEqualTo(ChatService.SUMMARY_CHARS);
            assertThat(schema.at("/properties/options/maxItems").asInt()).isEqualTo(ChatService.MAX_OPTIONS);
            // What the configuration sets is still sent, and the tools.
            assertThat(r.path("max_tokens").asInt()).isEqualTo(3072);
            assertThat(r.path("model").asText()).isNotBlank();
            assertThat(r.path("tools").toString()).contains("searchLaw");
        });
    }

    @Test
    void aTextTheServerStoppedAtItsLimitIsServedCutBack() {
        String summary = "Согтуугаар тээврийн хэрэгсэл жолоодсон бол Зөрчлийн тухай хуулийн 14.7-д заасны дагуу "
                + "торгох, жолоодох эрхийг хасах шийтгэл оногдуулна. Шийтгэл оногдуулсан шийдвэрийг эс зөвшөөрвөл "
                + "гомдол гаргаж болно, гомдлоо бичгээр гаргах бөгөөд шийдвэрийг хүлээн авсан өдрөөс эхлэн тоолно. "
                + "Хэргийг хянан шийдвэрлэх явцад та өөрийн тайлбарыг гаргаж, нотлох баримтаа ирүүлэх эрхтэй бөгөөд "
                + "өмгөөлөгчийн туслалцаа авч болно. Эрх бүхий албан тушаалтан эцсийн хэмжээг тогтоох ба шүүх хянан "
                + "шийдвэрлэх боломжтой, иргэн өөрийн эрх ашгийг хамгаалах зорилгоор холбогдох байгууллагад хандаж";
        assertThat(summary.length()).isGreaterThan(ChatService.SUMMARY_CHARS);
        written = a -> a.put("situationSummary", summary.substring(0, ChatService.SUMMARY_CHARS));
        AnswerContract a = chat.answer("Согтуу жолоодсон");

        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);
        assertThat(a.situationSummary()).endsWith("өмгөөлөгчийн туслалцаа авч болно.");
    }

    @Test
    void theModelIsStoppedOnceItsAnswerCanOnlyBeRefused() throws InterruptedException {
        // As the 4B wrote on 2026-12-25, twice: an option's cost of "0
        // төгрөг", which no tool returned, and after it the sources at length.
        String tail = "Согтуугаар жолоодсон тохиолдолд хамаарах заалт. ".repeat(60);
        written = a -> {
            ((ObjectNode) a.get("options").get(0)).put("costMn", "0 төгрөг");
            ((ObjectNode) a.get("citations").get(1)).put("whyRelevant", tail);
            return a;
        };
        pauseMs = 20;
        long started = System.nanoTime();
        AnswerContract a = chat.answer("Согтуу жолоодсон");
        long ms = (System.nanoTime() - started) / 1_000_000;

        assertThat(a.confidence()).isEqualTo(Confidence.INSUFFICIENT);
        // Stopped once the model went past the option, not at the end of its
        // reply: the server saw its reader go away and sent no more.
        Thread.sleep(300);
        int sentThen = sent.get();
        Thread.sleep(300);
        assertThat(sent.get()).isEqualTo(sentThen);
        assertThat(sentThen).isLessThan(pieces.get() / 2);
        assertThat(ms).isLessThan(pieces.get() * pauseMs / 2);
    }

    @Test
    void aFigureInATextTheAnswerDropsStopsNothing() {
        // A step with a tool's name in it is the rules copied out, dropped
        // from the answer: its figure is not the answer's, and the model goes
        // on to the end.
        written = a -> {
            ((ArrayNode) a.get("immediateSteps")).add("calculatePenalty 0 төгрөг гэж буцаасан.");
            return a;
        };
        pauseMs = 2;
        AnswerContract a = chat.answer("Согтуу жолоодсон");

        assertThat(a.confidence()).isEqualTo(Confidence.MEDIUM);
        assertThat(a.immediateSteps()).noneMatch(s -> s.contains("calculatePenalty"));
        assertThat(sent.get()).isEqualTo(pieces.get());
    }

    static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            s.createContext("/v1/chat/completions", ex -> {
                JsonNode req = M.readTree(ex.getRequestBody());
                requests.add(req);
                ObjectNode reply = ChatFlowDbTest.reply(req);
                JsonNode message = reply.path("choices").path(0).path("message");
                if (message.path("content").isTextual()) {
                    ObjectNode answer = (ObjectNode) M.readTree(message.get("content").asText());
                    String content = M.writeValueAsString(written.apply(answer));
                    ((ObjectNode) message).put("content", content);
                    pieces.set((content.length() + ChatFlowDbTest.PIECE - 1) / ChatFlowDbTest.PIECE);
                }
                ChatFlowDbTest.respond(ex, req, reply, pauseMs, sent);
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
