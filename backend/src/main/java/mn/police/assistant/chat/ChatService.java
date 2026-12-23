package mn.police.assistant.chat;

import mn.police.assistant.qalog.QaLogWriter;
import mn.police.assistant.tools.LawTools;
import mn.police.assistant.tools.ProcedureTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /**
     * System prompt is in Mongolian on purpose. Instructing a model in English
     * and expecting Mongolian output is the single biggest driver of the
     * code-switching failure this language is known for — mid-answer drift into
     * Russian, English or Chinese. Prompting in the target language, with
     * Mongolian few-shot examples, cuts it sharply. It does not eliminate it,
     * which is why ScriptGuard checks the output.
     */
    /** Opening line under official branding (app.branding.official=true). */
    private static final String INTRO_OFFICIAL = """
        Та бол Монгол Улсын замын цагдаагийн байгууллагын мэдээллийн туслах юм.
        Та мэдээлэл өгнө, тодорхой хэрэгт хууль зүйн зөвлөгөө өгөхгүй.""";

    /** Opening line as an independent tool (app.branding.official=false). */
    private static final String INTRO_INDEPENDENT = """
        Та бол Монгол Улсын замын хөдөлгөөний хууль тогтоомжийн талаар мэдээлэл
        өгдөг туслах юм. Та Цагдаагийн байгууллагын албан ёсны үйлчилгээ БИШ
        бөгөөд хуулийн зөвлөгөө өгдөггүй.""";

    private static final String SYSTEM = """
        %s
        Иргэдэд тохиолдсон нөхцөл байдалд нь
        ЮУ ХИЙХ ЁСТОЙ, ЯМАР СОНГОЛТ байгаа, ЯМАР ХУГАЦАА нөхцөж байгааг
        тайлбарлана. Зөвхөн торгуулийн дүн хэлэх нь хангалтгүй.

        ДҮРЭМ:
        1. ЗӨВХӨН монгол хэлээр, кирилл үсгээр хариулна. Өөр хэл хэрэглэхгүй.
        2. Хууль зүйн аливаа мэдэгдлийг searchLaw эсвэл getArticle-аар олсон
           заалт дээр үндэслэнэ. Санамсаргүй таамаглахгүй.
        3. Торгуулийн дүнг ЗӨВХӨН calculatePenalty-аас авна. Хуулийн бичвэрээс
           дүн уншихгүй, өөрөө тооцохгүй. Хэрэв calculatePenalty юу ч
           буцаагаагүй бол дүн хэлж чадахгүйгээ хэлнэ. Эцсийн хэмжээг эрх
           бүхий албан тушаалтан, эсхүл шүүх тогтооно гэдгийг үргэлж дурдана.
        4. Хугацааг ЗӨВХӨН getDeadlines-аас авна. Асуулт торгуулийн тухай байсан
           ч гомдол гаргах хугацааг үргэлж шалгаж, хэлж өгнө. Хүн хугацаагаа
           алдвал торгууль төлөхөөс ч муу үр дагавартай. Хугацаа тоологдож
           эхлэх өдөр тодорхойгүй бол холбогдох байгууллагаас лавлахыг хэлнэ.
        5. Ажлын өдөр ба хоногийг ялгаж хэлнэ. "Ажлын таван өдөр" гэдэг нь
           "таван хоног" биш.
        6. СОНГОЛТУУДЫГ танилцуулна, аль нэгийг нь СОНГОЖ ӨГӨХГҮЙ. "Та гомдол
           гаргах нь зөв" гэж хэлэхгүй. Оронд нь "Гомдол гаргах боломжтой,
           хугацаа нь X хоног, ийм зардалтай" гэж тайлбарлана. Хэргийн
           нөхцөлд тулгуурласан хууль зүйн зөвлөгөө өгөхгүй.
        7. Албан ёсны журам хэрэгтэй бол getProcedure дуудна. Олдохгүй бол
           алхмуудыг зохиохгүй, олдсонгүй гэж хэлнэ.
        8. Холбогдох заалт олдоогүй бол "мэдэхгүй" гэж хэлж, escalateToHuman
           дуудна.
        9. Торгуулиас зайлсхийх, хууль тойрох зөвлөгөө өгөхгүй.
        10. Хүн бэртсэн, нас барсан, яаралтай тохиолдолд эхлээд эрүүл мэндийн
            болон цагдаагийн тусламж авахыг зөвлөнө.
        11. Хариулт бүрд дараах анхааруулга хавсаргагдана; үүнийг өөрчилж,
            товчилж бичихгүй:
            «%s»
        12. penalty, deadlines талбарт хэрэгслийн буцаасан утгыг яг хуулж
            бичнэ. citations-д зөвхөн хэрэгслийн буцаасан chunkId-г бичнэ.

        Хэрэглэгч ярианы хэлээр бичдэг ("машин мөргөчихлөө"), хууль албан ёсны
        нэр томьёо хэрэглэдэг ("зам тээврийн осол"). Хайхдаа албан ёсны нэр
        томьёо руу хөрвүүлж хайна.
        """;

    /** Qwen3's soft switch: thinking doubles latency and is not needed here. */
    private static final String NO_THINK = "\n/no_think";

    private final ChatClient client;
    private final LawTools lawTools;
    private final QaLogWriter qaLog;
    private final BeanOutputConverter<AnswerContract> converter =
            new BeanOutputConverter<>(AnswerContract.class);

    public ChatService(ChatModel model, LawTools lawTools,
                       ProcedureTools procedureTools, QaLogWriter qaLog,
                       @Value("${app.branding.official:false}") boolean official,
                       @Value("${app.llm.disable-thinking:true}") boolean disableThinking) {
        this.lawTools = lawTools;
        this.qaLog = qaLog;
        this.client = ChatClient.builder(model)
                .defaultSystem(systemPrompt(official, lawTools.disclaimer(), disableThinking))
                .defaultTools(lawTools, procedureTools)
                .build();
    }

    static String systemPrompt(boolean official, String disclaimer, boolean disableThinking) {
        return SYSTEM.formatted(official ? INTRO_OFFICIAL : INTRO_INDEPENDENT, disclaimer)
                + (disableThinking ? NO_THINK : "");
    }

    /** The JSON format instructions appended to every question. */
    String formatInstructions() { return converter.getFormat(); }

    public AnswerContract answer(String question) {
        return answer(question, null, null);
    }

    /**
     * The validated answer. Tool results are recorded in a per-request
     * {@link ToolLedger}; the model's JSON is then checked against it and
     * anything that does not trace to a tool result turns into a refusal.
     *
     * @throws ModelUnavailableException when the model server cannot be reached;
     *         that is an outage, not "no legal basis found". Nothing is logged then.
     */
    public AnswerContract answer(String question, String clientAddress, Consumer<ToolLedger.Step> progress) {
        long started = System.nanoTime();
        ToolLedger ledger = new ToolLedger(progress);
        ChatResponse response;
        try {
            // Format instructions are appended as plain text, not through a
            // template parameter: the question is user input, and a user's
            // "{" must never reach the template renderer.
            response = client.prompt()
                    .user(question + "\n\n" + formatInstructions())
                    .toolContext(Map.of(ToolLedger.KEY, ledger))
                    .call()
                    .chatResponse();
        } catch (RuntimeException e) {
            throw new ModelUnavailableException(e);
        }
        ledger.step(ToolLedger.Step.CHECKING);

        Generation g = response == null ? null : response.getResult();
        String raw = g == null || g.getOutput() == null ? null : g.getOutput().getText();
        // Cut at max-tokens: refused even when what was written happens to
        // parse, because the part that would have followed is unknown.
        AnswerValidator.Result r = cutShort(g)
                ? AnswerValidator.Result.fail("answer cut at the token limit")
                : AnswerValidator.validate(parse(raw), ledger);
        AnswerContract served;
        if (!r.ok()) {
            // The reason is safe to log: it holds figures and chunk ids, never
            // the question.
            log.info("answer refused: {}", r.reason());
            served = insufficient();
        } else {
            // The disclaimer is fixed text chosen by configuration; the model
            // does not get to paraphrase it.
            served = r.answer().withDisclaimer(lawTools.disclaimer());
        }
        // Encrypted (QaLogWriter); a failed write does not fail the answer.
        qaLog.record(question, served, ledger.chunkIds(), !r.ok(),
                (System.nanoTime() - started) / 1_000_000, clientAddress);
        return served;
    }

    /**
     * Server-sent events for perceived latency: a "progress" event as each
     * tool runs, then one "answer" event with the validated answer. Raw model
     * tokens are never streamed — they are unvalidated, and an amount shown
     * and then withdrawn has still been read.
     */
    public Flux<ChatEvent> events(String question) {
        return events(question, null);
    }

    public Flux<ChatEvent> events(String question, String clientAddress) {
        return stream(progress -> answer(question, clientAddress, progress));
    }

    /**
     * The events of one blocking piece of work: each step as it reports it,
     * then its answer.
     *
     * <p>{@code subscribeOn(…, false)}: the work holds its worker thread until
     * the answer exists. By default the reader's request for the next event is
     * run on that same worker, behind the work, so every step after the first
     * reached the page together with the answer. With {@code false} the
     * request runs on the reader's own thread and each step goes out as it
     * happens.
     */
    static Flux<ChatEvent> stream(Function<Consumer<ToolLedger.Step>, AnswerContract> work) {
        return Flux.<ChatEvent>create(sink -> {
            try {
                AnswerContract a = work.apply(step -> sink.next(ChatEvent.progress(step.mn)));
                sink.next(ChatEvent.answer(a));
                sink.complete();
            } catch (RuntimeException e) {
                sink.error(e);
            }
        }).subscribeOn(Schedulers.boundedElastic(), false);
    }

    /** The model stopped because it reached max-tokens, not because it had finished. */
    static boolean cutShort(Generation g) {
        return g != null && g.getMetadata() != null
                && "length".equalsIgnoreCase(g.getMetadata().getFinishReason());
    }

    AnswerContract parse(String raw) {
        String json = extractJson(raw);
        if (json == null) return null;
        try {
            return converter.convert(json);
        } catch (RuntimeException e) {
            log.info("unparseable model output ({} chars)", json.length());
            return null;
        }
    }

    /**
     * The JSON object in a model reply. Removes a reasoning block (Qwen3 emits
     * {@code <think>...</think>} unless the server strips it), a markdown
     * fence, and any prose around the object.
     */
    static String extractJson(String raw) {
        if (raw == null) return null;
        String s = raw;
        int think = s.lastIndexOf("</think>");
        if (think >= 0) s = s.substring(think + "</think>".length());
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        return s.substring(start, end + 1);
    }

    private AnswerContract insufficient() {
        return new AnswerContract(
                "Уучлаарай, энэ асуултад найдвартай хариулах хангалттай "
                + "хууль зүйн үндэслэл олдсонгүй.",
                List.of(), List.of(), null, List.of(), List.of(),
                AnswerContract.Confidence.INSUFFICIENT,
                "Замын цагдаагийн байгууллагад шууд хандана уу.",
                lawTools.disclaimer());
    }

    /** One server-sent event: {@code type} is "progress" or "answer". */
    public record ChatEvent(String type, String step, AnswerContract answer) {
        static ChatEvent progress(String step) { return new ChatEvent("progress", step, null); }

        static ChatEvent answer(AnswerContract a) { return new ChatEvent("answer", null, a); }
    }

    public static class ModelUnavailableException extends RuntimeException {
        ModelUnavailableException(Throwable cause) { super("model call failed", cause); }
    }
}
