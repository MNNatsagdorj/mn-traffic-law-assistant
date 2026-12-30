package mn.police.assistant.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import mn.police.assistant.faq.FaqService;
import mn.police.assistant.qalog.QaLogWriter;
import mn.police.assistant.retrieval.Chunk;
import mn.police.assistant.retrieval.LatinMongolian;
import mn.police.assistant.tools.LawTools;
import mn.police.assistant.tools.ProcedureTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.ai.util.json.JsonParser;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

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
        Хоёр төрлийн асуулт ирнэ:
        - МЭДЭЭЛЭЛ асуусан бол (жишээ нь "Хотын доторх хурдны хязгаар хэд
          вэ?", "Хамгаалах бүсийг хэн зүүх ёстой вэ?"): situationSummary-д
          хуулийн заалт дээр үндэслэн 1–2 өгүүлбэрээр ШУУД хариулж, тэр
          заалтыг citations-д иш татна. immediateSteps, options-ыг хоосон []
          үлдээнэ. Алхам, сонголт зохиохгүй.
        - Иргэнд НӨХЦӨЛ БАЙДАЛ тохиолдсон бол (жишээ нь "Осол гарлаа, одоо
          яах вэ?"): ЮУ ХИЙХ ЁСТОЙ, ЯМАР СОНГОЛТ байгаа, ЯМАР ХУГАЦАА
          нөхцөж байгааг тайлбарлана. Зөвхөн торгуулийн дүн хэлэх нь
          хангалтгүй.

        ДҮРЭМ:
        1. ЗӨВХӨН монгол хэлээр, кирилл үсгээр хариулна. Өөр хэл хэрэглэхгүй.
        2. Хууль зүйн аливаа мэдэгдлийг searchLaw эсвэл getArticle-аар олсон
           заалт дээр үндэслэнэ. Санамсаргүй таамаглахгүй.
        3. Торгуулийн дүнг ЗӨВХӨН calculatePenalty-аас авна. Хуулийн бичвэрээс
           дүн уншихгүй, өөрөө тооцохгүй. Хэрэв calculatePenalty юу ч
           буцаагаагүй бол дүн хэлж чадахгүйгээ хэлнэ. Эцсийн хэмжээг эрх
           бүхий албан тушаалтан, эсхүл шүүх тогтооно гэдгийг үргэлж дурдана.
           Сонголт зардалгүй, эсвэл зардал нь тодорхойгүй бол costMn-д тоо
           бичихгүй, null үлдээнэ.
        4. Хугацааг ЗӨВХӨН getDeadlines-аас авна. Асуулт торгуулийн тухай байсан
           ч гомдол гаргах хугацааг үргэлж шалгаж, хэлж өгнө. Хүн хугацаагаа
           алдвал торгууль төлөхөөс ч муу үр дагавартай. Хугацаа тоологдож
           эхлэх өдөр тодорхойгүй бол холбогдох байгууллагаас лавлахыг хэлнэ.
        5. Ажлын өдөр ба хоногийг ялгаж хэлнэ. "Ажлын таван өдөр" гэдэг нь
           "таван хоног" биш.
        6. СОНГОЛТУУДЫГ танилцуулна, аль нэгийг нь СОНГОЖ ӨГӨХГҮЙ. "Та гомдол
           гаргах нь зөв" гэж хэлэхгүй. Оронд нь "Гомдол гаргах боломжтой"
           гэж сонголт болгон танилцуулна. Хэргийн
           нөхцөлд тулгуурласан хууль зүйн зөвлөгөө өгөхгүй.
        7. Албан ёсны журам хэрэгтэй бол getProcedure дуудна. Олдохгүй бол
           алхмуудыг зохиохгүй, олдсонгүй гэж хэлнэ.
        8. Холбогдох заалт олдоогүй бол "мэдэхгүй" гэж хэлж, escalateToHuman
           дуудна.
        9. Торгуулиас зайлсхийх, хууль тойрох зөвлөгөө өгөхгүй.
        10. Хүн бэртсэн, нас барсан, яаралтай тохиолдолд эхлээд эрүүл мэндийн
            болон цагдаагийн тусламж авахыг зөвлөнө.
        11. Хариултын доор тогтсон анхааруулгыг систем өөрөө нэмнэ: та
            анхааруулга бичихгүй.
        12. Торгууль, хугацааг систем хэрэгслийн үр дүнгээс өөрөө нэмж
            харуулна: та тэдгээрийг JSON-д бичихгүй. Сонголт хугацаатай
            холбоотой бол getDeadlines-ийн буцаасан id-г deadlineId-д бичнэ,
            үгүй бол null. citations-д зөвхөн хэрэгслийн буцаасан chunkId-г
            бичнэ. part-д хамаарах хэсгийн дугаарыг бичнэ: бичвэрт мөрийн
            эхэнд байгаа дугаар ("5.Жолооч:" бол "5").
        13. ТОВЧ бичнэ: хариулт урт байх тусам удаан, уншихад хэцүү.
            situationSummary 1–2 өгүүлбэр. immediateSteps 4 хүртэл, тус бүр
            нэг богино өгүүлбэр. options 3 хүртэл; descriptionMn, costMn тус
            бүр нэг өгүүлбэр. citations 3 хүртэл, whyRelevant нэг богино
            өгүүлбэр; заалтын бичвэрийг хуулж бичихгүй, систем өөрөө
            харуулна. Нэг зүйлийг хоёр удаа бичихгүй.

        Систем асуултаар нь нэг удаа хайж, үр дүнг нь өгсөн байна. Тэр
        хангалтгүй бол л searchLaw-г дахин дуудна. Хэрэглэгч ярианы хэлээр
        бичдэг ("машин мөргөчихлөө"), хууль албан ёсны нэр томьёо хэрэглэдэг
        ("зам тээврийн осол"): дахин хайхдаа албан ёсны нэр томьёо руу
        хөрвүүлж хайна. Асуултад байхгүй зүйл нэмж хайхгүй.
        """;

    /** Qwen3's soft switch: thinking doubles latency and is not needed here. */
    private static final String NO_THINK = "\n/no_think";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The answer's format instructions, as the model is shown them (modelFormat). */
    static final String FORMAT = modelFormat(new BeanOutputConverter<>(AnswerContract.class));

    /**
     * The step shown while a question waits for the model (ModelGate). The
     * citizen site shows each new count in place of the one before; it
     * recognises the step by these opening words.
     */
    static final String WAITING = "Дараалалд хүлээж байна: таны өмнө %d асуулт байна";

    private final ChatClient client;
    private final LawTools lawTools;
    private final ProcedureTools procedureTools;
    private final LatinMongolian latin;
    private final QaLogWriter qaLog;
    private final ModelGate gate;
    private final FaqService faqs;
    /** The model server is held to the answer's schema and its limits (limitedSchema). */
    private final boolean answerLimits;
    private final BeanOutputConverter<AnswerContract> converter =
            new BeanOutputConverter<>(AnswerContract.class);

    /**
     * @param answerLimits hold the model server to the answer's schema with
     *         its limits (limitedSchema), as response_format. Then the model
     *         writes the answer and nothing else: no tool call of its own
     *         after the service's search and deadlines (conversation), which
     *         the 4B on Ollama never made anyway (README, "A model on a small
     *         graphics card"). Profile "ollama" only: a server must constrain
     *         its output to the schema for this to bound anything.
     */
    public ChatService(ChatModel model, LawTools lawTools, LatinMongolian latin,
                       ProcedureTools procedureTools, QaLogWriter qaLog, ModelGate gate, FaqService faqs,
                       @Value("${app.branding.official:false}") boolean official,
                       @Value("${app.llm.disable-thinking:true}") boolean disableThinking,
                       @Value("${app.llm.answer-limits:false}") boolean answerLimits) {
        this.lawTools = lawTools;
        this.procedureTools = procedureTools;
        this.latin = latin;
        this.qaLog = qaLog;
        this.gate = gate;
        this.faqs = faqs;
        this.answerLimits = answerLimits;
        ChatClient.Builder builder = ChatClient.builder(model)
                .defaultSystem(systemPrompt(official, disableThinking))
                .defaultTools(lawTools, procedureTools);
        if (answerLimits) builder.defaultOptions(OpenAiChatOptions.builder().responseFormat(answerFormat()).build());
        this.client = builder.build();
    }

    /**
     * The rules, then the answer's format instructions, then Qwen3's switch.
     *
     * <p>The format is here, not after the question: a model server keeps the
     * start of the previous prompt it read (llama.cpp's prompt cache, vLLM's
     * prefix caching) and reads only from the first token that differs. The
     * system prompt and the tools are the same for every question, so they
     * are read once; the format, about 550 tokens, was read again with every
     * question, some 25 seconds each on a CPU.
     */
    static String systemPrompt(boolean official, boolean disableThinking) {
        return SYSTEM.formatted(official ? INTRO_OFFICIAL : INTRO_INDEPENDENT)
                + "\n" + FORMAT
                + (disableThinking ? NO_THINK : "");
    }

    /**
     * The longest whyRelevant the schema allows; what is served is cut at
     * AnswerValidator.WHY_CHARS. A length, not a description: given one
     * ("Нэг богино өгүүлбэр: энэ заалт яагаад хамаатай…"), the 4B opened every
     * whyRelevant with its words.
     */
    static final int WHY_ASKED = 120;

    /**
     * The format instructions with the answer's schema less the fields the
     * service fills in itself: the disclaimer (fixed text) and a citation's
     * law, article and quote (from its chunk id and the text the tool
     * returned for it, AnswerValidator.asRecorded). The penalty and the
     * deadlines are the service's too (AnswerValidator.penaltyFor and
     * deadlinesFor), but stay, cut down to a cue (below). A citation's part is the model's
     * to name, and the service keeps it only when the text has it. The model
     * is not asked to write what is overwritten: every word it writes is
     * time, minutes of it on a CPU. Compact, for the same reason.
     *
     * <p>The properties are in the order the answer is read, summary first.
     * The schema lists them alphabetically, and the model writes them in the
     * order it is shown them: citations first, the summary last, after the
     * token limit had been reached.
     */
    static String modelFormat(BeanOutputConverter<AnswerContract> converter) {
        String schema = converter.getJsonSchema();
        String full = converter.getFormat();
        try {
            if (!full.contains(schema)) throw new IllegalStateException("the format does not hold its schema");
            return full.replace(schema, JSON.writeValueAsString(modelSchema(converter)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The answer's schema as the model is shown it (modelFormat). */
    static ObjectNode modelSchema(BeanOutputConverter<AnswerContract> converter) {
        try {
            ObjectNode root = (ObjectNode) JSON.readTree(converter.getJsonSchema());
            drop(root, "disclaimer");
            // Only an answer an official approved is marked reviewed (FaqService).
            drop(root, "reviewed");
            // The penalty and the deadlines are the service's (whatever the
            // model writes there is ignored), but they stay in the schema, small
            // and optional. All their fields were required, so the model wrote
            // them even with no tool result to copy: zeros, or a figure of its
            // own. Left out altogether, they took away the model's cue to look
            // things up first: the 4B called searchLaw first with a probability
            // of 0.38–0.43 instead of 0.99 (first token, on Ollama, 2026-12-24).
            // This shape brought it back to 0.93–0.98.
            ObjectNode penalty = property(root, "penalty");
            keepOnly(penalty, "unitsMin", "unitsMax");
            order(penalty, AnswerContract.PenaltyRange.class);
            keepOnly(items(root, "deadlines"), "id");
            unrequire(root, "penalty");
            unrequire(root, "deadlines");
            ObjectNode citation = items(root, "citations");
            drop(citation, "lawId");
            drop(citation, "article");
            // Copying provisions out was most of what the model wrote: the
            // service shows the cited text's opening instead.
            drop(citation, "quote");
            // Asked for one short sentence in the rules, the model on the small
            // GPU still copied whole provisions in here.
            property(citation, "whyRelevant").put("maxLength", WHY_ASKED);
            ObjectNode option = items(root, "options");
            // An integer was required, so "no deadline" was written as 0.
            property(option, "deadlineId").set("type", JSON.createArrayNode().add("integer").add("null"));
            order(root, AnswerContract.class);
            order(option, AnswerContract.Option.class);
            order(citation, AnswerContract.Citation.class);
            return root;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /*
     * The longest each text of the answer may be, and how many of each list,
     * when the model server is held to the schema (app.llm.answer-limits).
     * Room for what the rules ask (a summary of one or two sentences, a step,
     * a description or a cost of one), not for a provision copied out, some
     * 300 characters each, which was what the 4B wrote until it was cut at
     * the token limit (README item 39). A chunk id is at most 26 characters
     * in the corpus, a part 8.
     *
     * Raised from 300, 140, 160 and 100 (summary, step, description, cost):
     * the 4B ran past those, and a text stopped mid-sentence was served cut
     * (README item 42). The answer is streamed now, so a longer one is read
     * while it is written.
     *
     * At most 500 + 4 × 220 + 3 × (60 + 240 + 160 + 2 × 40) + 3 × (40 + 16
     * + 120) + 160 = 3,688 characters of text, some 4,300 with the JSON
     * around it: about 2,400 tokens at the 1.8 characters a token measured
     * for this Mongolian, under the 3,072 the profile "ollama" allows.
     */
    static final int SUMMARY_CHARS = 500;
    static final int STEP_CHARS = 220;
    static final int LABEL_CHARS = 60;
    static final int DESCRIPTION_CHARS = 240;
    static final int COST_CHARS = 160;
    static final int ESCALATION_CHARS = 160;
    static final int ID_CHARS = 40;
    static final int PART_CHARS = 16;
    static final int MAX_STEPS = 4;
    static final int MAX_OPTIONS = 3;
    static final int MAX_OPTION_CITATIONS = 2;
    static final int MAX_CITATIONS = 3;
    static final int MAX_DEADLINES = 3;

    /**
     * The model's schema with those limits, which a server that constrains
     * its output to a schema (Ollama, given it as response_format) cannot
     * write past: the answer then always ends before max-tokens, where it
     * used to be cut and refused. A text the server stops at its limit is
     * cut back to a sentence or a word ({@link #cutBack}). The escalation
     * may be null: held to a string, the model writes something.
     */
    static ObjectNode limitedSchema(BeanOutputConverter<AnswerContract> converter) {
        ObjectNode root = modelSchema(converter);
        property(root, "situationSummary").put("maxLength", SUMMARY_CHARS);
        property(root, "immediateSteps").put("maxItems", MAX_STEPS);
        items(root, "immediateSteps").put("maxLength", STEP_CHARS);
        property(root, "options").put("maxItems", MAX_OPTIONS);
        ObjectNode option = items(root, "options");
        property(option, "labelMn").put("maxLength", LABEL_CHARS);
        property(option, "descriptionMn").put("maxLength", DESCRIPTION_CHARS);
        property(option, "costMn").put("maxLength", COST_CHARS);
        property(option, "citationChunkIds").put("maxItems", MAX_OPTION_CITATIONS);
        items(option, "citationChunkIds").put("maxLength", ID_CHARS);
        property(root, "deadlines").put("maxItems", MAX_DEADLINES);
        property(root, "citations").put("maxItems", MAX_CITATIONS);
        ObjectNode citation = items(root, "citations");
        property(citation, "chunkId").put("maxLength", ID_CHARS);
        property(citation, "part").put("maxLength", PART_CHARS);
        property(root, "escalation").put("maxLength", ESCALATION_CHARS)
                .set("type", JSON.createArrayNode().add("string").add("null"));
        return root;
    }

    /** The answer schema as response_format: the server writes nothing else. */
    static ResponseFormat answerFormat() {
        try {
            return new ResponseFormat(ResponseFormat.Type.JSON_SCHEMA,
                    JSON.writeValueAsString(limitedSchema(new BeanOutputConverter<>(AnswerContract.class))));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The answer with each text the server stopped at its limit cut back
     * ({@link #cutBack}): to its last full sentence, else its last word.
     */
    static AnswerContract cutBack(AnswerContract a) {
        if (a == null) return null;
        List<String> steps = a.immediateSteps() == null ? null
                : a.immediateSteps().stream().map(s -> cutBack(s, STEP_CHARS)).toList();
        List<AnswerContract.Option> options = a.options() == null ? null : a.options().stream()
                .map(o -> o == null ? null : new AnswerContract.Option(cutBack(o.labelMn(), LABEL_CHARS),
                        cutBack(o.descriptionMn(), DESCRIPTION_CHARS), cutBack(o.costMn(), COST_CHARS),
                        o.deadlineId(), o.citationChunkIds()))
                .toList();
        List<AnswerContract.Citation> citations = a.citations() == null ? null : a.citations().stream()
                .map(c -> c == null ? null : new AnswerContract.Citation(c.chunkId(), c.lawId(), c.article(),
                        c.part(), c.quote(), cutBack(c.whyRelevant(), WHY_ASKED)))
                .toList();
        return new AnswerContract(cutBack(a.situationSummary(), SUMMARY_CHARS), steps, options, a.penalty(),
                a.deadlines(), citations, a.confidence(), cutBack(a.escalation(), ESCALATION_CHARS),
                a.disclaimer(), a.reviewed());
    }

    /**
     * A text of {@code limit} characters or more, which the server stopped
     * mid-word, to its last full sentence, else, when it has none, to its
     * last word and "…". Shorter texts, as they are. It was cut at a word
     * whenever the last sentence ended before half the limit, and a step
     * ending "…14.11 дугаар зүйлийн 4…" was served (2026-12-25).
     */
    static String cutBack(String text, int limit) {
        if (text == null || text.length() < limit) return text;
        if (text.matches("(?s).*[.!?…]\\s*")) return text;
        int sentence = -1;
        for (int i = 0; i < text.length() - 1; i++) {
            char c = text.charAt(i);
            if ((c == '.' || c == '!' || c == '?') && Character.isWhitespace(text.charAt(i + 1))) sentence = i;
        }
        if (sentence >= 0) return text.substring(0, sentence + 1);
        int word = text.lastIndexOf(' ');
        String kept = word > 0 ? text.substring(0, word) : text;
        return kept.replaceAll("[\\s,;:–—-]+$", "") + "…";
    }

    private static ObjectNode items(ObjectNode object, String array) {
        if (!(property(object, array).get("items") instanceof ObjectNode items)) {
            throw new IllegalStateException("no item schema for " + array + " in the answer schema");
        }
        return items;
    }

    private static ObjectNode property(ObjectNode object, String name) {
        if (!(object.get("properties") instanceof ObjectNode properties)
                || !(properties.get(name) instanceof ObjectNode property)) {
            throw new IllegalStateException("no property " + name + " in the answer schema");
        }
        return property;
    }

    /** The object's properties, and its required list, in the order of the record's components. */
    private static void order(ObjectNode object, Class<? extends Record> type) {
        ObjectNode properties = (ObjectNode) object.get("properties");
        ObjectNode ordered = JSON.createObjectNode();
        for (RecordComponent c : type.getRecordComponents()) {
            if (properties.has(c.getName())) ordered.set(c.getName(), properties.get(c.getName()));
        }
        if (ordered.size() != properties.size()) {
            throw new IllegalStateException("a property of " + type.getSimpleName() + " is not one of its components");
        }
        object.set("properties", ordered);
        if (object.get("required") instanceof ArrayNode required) {
            ArrayNode inOrder = JSON.createArrayNode();
            ordered.fieldNames().forEachRemaining(name -> {
                for (var r : required) if (name.equals(r.asText())) inOrder.add(name);
            });
            object.set("required", inOrder);
        }
    }

    /** The object with only these properties, required as they were. */
    private static void keepOnly(ObjectNode object, String... names) {
        List<String> keep = List.of(names);
        List<String> others = new java.util.ArrayList<>();
        object.get("properties").fieldNames().forEachRemaining(n -> { if (!keep.contains(n)) others.add(n); });
        others.forEach(n -> drop(object, n));
        if (object.get("properties").size() != keep.size()) {
            throw new IllegalStateException("not every one of " + keep + " is in the answer schema");
        }
    }

    /** The property stays, but the model may leave it out. */
    private static void unrequire(ObjectNode object, String property) {
        property(object, property);
        if (object.get("required") instanceof ArrayNode required) {
            for (int i = required.size() - 1; i >= 0; i--) {
                if (property.equals(required.get(i).asText())) required.remove(i);
            }
        }
    }

    private static void drop(ObjectNode object, String property) {
        if (!(object.get("properties") instanceof ObjectNode properties) || properties.remove(property) == null) {
            throw new IllegalStateException("no property " + property + " in the answer schema");
        }
        if (object.get("required") instanceof ArrayNode required) {
            for (int i = required.size() - 1; i >= 0; i--) {
                if (property.equals(required.get(i).asText())) required.remove(i);
            }
        }
    }

    public AnswerContract answer(String question) {
        return answer(question, null, null);
    }

    /**
     * The validated answer. Tool results are recorded in a per-request
     * {@link ToolLedger}; the model's JSON is then checked against it and
     * anything that does not trace to a tool result turns into a refusal.
     *
     * @param events told each step as it starts, in the words the page shows,
     *         and what the search with the question found, before the answer
     *         exists ({@link ChatEvent}); null tells nothing
     * @throws ModelUnavailableException when the model server cannot be reached,
     *         or the question was given up while it waited for its turn; that
     *         is an outage, not "no legal basis found". Nothing is logged then.
     */
    public AnswerContract answer(String question, String clientAddress, Consumer<ChatEvent> events) {
        long started = System.nanoTime();
        // An answer staff wrote and an official approved, when the question is
        // close enough to the one it was written for: at once, with no search
        // and no model, and labelled as reviewed on the page.
        FaqService.Found reviewed = faqs.consult(question).orElse(null);
        if (reviewed instanceof FaqService.Served faq) {
            qaLog.record(question, faq.answer(), faq.chunkIds(), null,
                    (System.nanoTime() - started) / 1_000_000, clientAddress, FAQ_MODEL + faq.faqId());
            return faq.answer();
        }
        Consumer<ChatEvent> tell = events == null ? e -> {} : events;
        // Only near one: its question is offered first, and the reader who
        // asked the same takes its answer (taken) without waiting for the
        // model's, which goes on meanwhile for the reader who did not.
        if (reviewed instanceof FaqService.Offered offered) send(tell, ChatEvent.offer(offered));
        ToolLedger ledger = new ToolLedger(step -> tell.accept(ChatEvent.progress(step.mn)));
        // Searched before the model's turn, and before waiting for it: a
        // search needs no model, and the reader can read what it found while
        // the answer is written.
        List<Message> conversation = conversation(question, ledger,
                hits -> send(tell, ChatEvent.found(hits)));
        AnswerDraft draft = new AnswerDraft(ledger);
        String finish = null;
        long firstWordAt = 0;
        Integer tokens = null;
        String stoppedFor = null;
        // The model is held for all the rounds of this question: a question
        // in between would push this one's prompt out of the server's cache.
        // Streamed, so the page can show the answer as it is written
        // (AnswerDraft); closing the stream, when the reader goes away, ends
        // the model's request with it.
        try (ModelGate.Turn turn = gate.enter(
                ahead -> send(tell, ChatEvent.progress(WAITING.formatted(ahead))));
             // The question as a message, not through a template parameter: it
             // is user input, and a user's "{" must never reach the template
             // renderer. The format is in the system prompt.
             Stream<ChatResponse> written = client.prompt()
                     .messages(conversation)
                     .toolContext(Map.of(ToolLedger.KEY, ledger))
                     .stream()
                     .chatResponse()
                     .toStream()) {
            String round = null;
            boolean writing = false;
            long shownAt = 0;
            for (Iterator<ChatResponse> it = written.iterator(); it.hasNext(); ) {
                ChatResponse response = it.next();
                if (response == null) continue;
                // A round after a tool call has an id of its own: only the
                // last round's text is the answer, as call() returns it.
                String id = response.getMetadata() == null ? null : response.getMetadata().getId();
                if (id != null && !id.isBlank() && !id.equals(round)) {
                    if (round != null) draft.restart();
                    round = id;
                }
                Usage usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
                if (usage != null && usage.getCompletionTokens() != null && usage.getCompletionTokens() > 0) {
                    tokens = usage.getCompletionTokens();
                }
                Generation g = response.getResult();
                if (g == null) continue;
                String piece = g.getOutput() == null ? null : g.getOutput().getText();
                if (piece != null && !piece.isEmpty()) {
                    draft.append(piece);
                    if (!writing) {
                        writing = true;
                        firstWordAt = System.nanoTime();
                        ledger.step(ToolLedger.Step.WRITING);
                    }
                    long now = System.nanoTime();
                    if (now - shownAt >= DRAFT_EVERY_NANOS) {
                        shownAt = now;
                        Optional<AnswerDraft.Draft> d = draft.next();
                        if (events != null) d.ifPresent(x -> send(tell, ChatEvent.draft(x)));
                        // Refused whatever comes next: the model is stopped,
                        // and the reader is not kept waiting for its end.
                        stoppedFor = refusedAlready(draft, question, ledger);
                        if (stoppedFor != null) break;
                    }
                }
                String reason = g.getMetadata() == null ? null : g.getMetadata().getFinishReason();
                if (reason != null && !reason.isBlank()) finish = reason;
            }
            if (events != null && stoppedFor == null) draft.next().ifPresent(d -> send(tell, ChatEvent.draft(d)));
        } catch (InterruptedException e) {
            // The reader went away while the question waited.
            Thread.currentThread().interrupt();
            throw new ModelUnavailableException(e);
        } catch (RuntimeException e) {
            throw new ModelUnavailableException(e);
        }
        ledger.step(ToolLedger.Step.CHECKING);

        String raw = draft.raw();
        // Counts only, never the text: how long the answer was and how fast it
        // came, the tokens when the server reports them (stream-usage).
        if (firstWordAt != 0) {
            log.info("answer written: {} chars, {} tokens, {} ms from the first word, finish {}", raw.length(),
                    tokens == null ? "?" : tokens, (System.nanoTime() - firstWordAt) / 1_000_000,
                    stoppedFor != null ? "stopped early" : finish);
        }
        // Cut at max-tokens: refused even when what was written happens to
        // parse, because the part that would have followed is unknown.
        AnswerValidator.Result r = stoppedFor != null ? AnswerValidator.Result.fail(stoppedFor)
                : cutShort(finish) ? AnswerValidator.Result.fail("answer cut at the token limit")
                : AnswerValidator.validate(answerLimits ? cutBack(parse(raw)) : parse(raw), ledger, question);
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
        qaLog.record(question, served, ledger.chunkIds(), r.reason(),
                (System.nanoTime() - started) / 1_000_000, clientAddress);
        return served;
    }

    /**
     * The reviewed answer {@code faqId}, which the reader was offered with the
     * answer to {@code question} ("offer" event) and took in its place: when
     * it is still what the question is offered or served (FaqService.taken),
     * logged with {@link #FAQ_TAKEN}. The answer the model was writing is not
     * logged: the page stops waiting for it, which ends it.
     *
     * @return empty when it no longer is: retired, its law changed, another id
     * @throws ModelUnavailableException when the embedding server or the
     *         database does not answer: not now, rather than not this one
     */
    public Optional<AnswerContract> taken(String question, long faqId, String clientAddress) {
        long started = System.nanoTime();
        Optional<FaqService.Served> faq;
        try {
            faq = faqs.taken(question, faqId);
        } catch (RuntimeException e) {
            throw new ModelUnavailableException(e);
        }
        faq.ifPresent(f -> qaLog.record(question, f.answer(), f.chunkIds(), null,
                (System.nanoTime() - started) / 1_000_000, clientAddress, FAQ_TAKEN + f.faqId()));
        return faq.map(FaqService.Served::answer);
    }

    /**
     * qa_log's model for a reviewed answer, with its id after it ("faq:12"):
     * the log tells which questions were answered by which reviewed answer,
     * and which by the model.
     */
    public static final String FAQ_MODEL = "faq:";

    /**
     * qa_log's model for a reviewed answer offered and taken ("faq-taken:12"):
     * questions their askers found to be one a reviewed answer was written
     * for, though the embedding did not, for staff to add as its wordings.
     */
    public static final String FAQ_TAKEN = "faq-taken:";

    /** The id of the search the service runs with the question itself (conversation). */
    static final String QUESTION_SEARCH = "search_question";

    /** The ids of its getDeadlines calls for what that search found, the kind after it. */
    static final String FOUND_DEADLINES = "deadlines_found_";

    /** The ids of its calculatePenalty calls for the parts that search found, numbered. */
    static final String FOUND_PENALTY = "penalty_found_";

    /**
     * How many of those calls: the fines of the first hits that have one.
     * Handed the fines of all five hits (14.7 part 5, 27.10 part 5 and 27.2
     * of the criminal code, 14.11 part 4), the 4B listed all four as the
     * cost of an appeal (2026-12-25).
     */
    static final int FOUND_FINES = 2;

    /**
     * The question, then a searchLaw call with the question itself as the
     * query and what it returned, as if the model had made it. The model goes
     * on from there: it may search again, in the law's own terms, and call
     * the other tools. When the search fails (the embedding server is down),
     * the question alone, and the model searches as before.
     *
     * <p>A question typed in Latin letters is searched in Cyrillic
     * ({@link LatinMongolian#asSearched}), every question starting with a
     * capital, and the call shows the model that spelling.
     * What was found goes to {@code found} as well, when there is any, as
     * the law has it; the model is shown it with its amounts hidden
     * ({@link LawTools#forModel}).
     *
     * <p>Left to the model, the first search went wrong two ways (Qwen3-4B on
     * the GPU, 2026-12-24). It rewrote the query and lost the answer: asked
     * which vehicles a B licence covers, it searched "… тээврийн осол"
     * (traffic accident, in no word of the question) and got the rules for a
     * broken brake, while the question as typed, even in Latin letters, finds
     * Дүрэм 2.1, the definition of the categories, among the first five hits.
     * Or it did not search at all: it wrote the search as the answer, or
     * answered at once. And the model's first turn was 15 to 25 seconds of
     * writing a query.
     *
     * <p>Then, for each kind of deadline the provisions found set (an appeal,
     * paying a fine; {@link ProcedureTools#kindsIn}), a getDeadlines call for
     * that kind and what it returned, as if the model had made those too. On
     * Ollama the 4B never called getDeadlines (README, "A model on a small
     * graphics card"), so asked how long one has to appeal a fine, it had no
     * deadline to give: it could not write the five working days the
     * provision it cited sets, since a duration no tool returned is refused.
     * The deadlines come from the table, as when the model asks for them.
     *
     * <p>Then, for each hit that shows one part (Зөрчлийн тухай хууль is cut
     * one part per chunk, README item 40), a calculatePenalty call for that
     * part, as an individual, and what it returned, when it returned a
     * range: for the first {@link #FOUND_FINES} that have one. The 4B did
     * not call calculatePenalty either: asked about drunk driving it found
     * 14.7 part 5, had no fine to give, and wrote out a
     * licence term of its own, which was refused (README item 40). A hit
     * that shows several parts gets none: which of them is meant is the
     * model's to say, and a range over all of them says nothing.
     */
    List<Message> conversation(String question, ToolLedger ledger, Consumer<List<LawTools.SearchHit>> found) {
        UserMessage asked = new UserMessage(question);
        ToolContext context = new ToolContext(Map.of(ToolLedger.KEY, ledger));
        String query;
        List<LawTools.SearchHit> hits;
        try {
            query = latin.asSearched(question);
            hits = lawTools.search(query, null, context);
        } catch (RuntimeException e) {
            log.warn("search with the question failed: {}", e.getClass().getSimpleName());
            return List.of(asked);
        }
        if (!hits.isEmpty()) found.accept(hits);
        List<AssistantMessage.ToolCall> calls = new ArrayList<>();
        List<ToolResponseMessage.ToolResponse> results = new ArrayList<>();
        calls.add(new AssistantMessage.ToolCall(QUESTION_SEARCH, "function", "searchLaw",
                JsonParser.toJson(Map.of("query", query))));
        // The page reads the law's words; the model, as searchLaw shows them.
        results.add(new ToolResponseMessage.ToolResponse(QUESTION_SEARCH, "searchLaw",
                JsonParser.toJson(LawTools.forModel(hits))));
        try {
            for (String kind : procedureTools.kindsIn(hits.stream().map(LawTools.SearchHit::chunkId).toList())) {
                List<AnswerContract.Deadline> deadlines = procedureTools.getDeadlines(kind, null, context);
                calls.add(new AssistantMessage.ToolCall(FOUND_DEADLINES + kind, "function", "getDeadlines",
                        JsonParser.toJson(Map.of("kind", kind))));
                results.add(new ToolResponseMessage.ToolResponse(FOUND_DEADLINES + kind, "getDeadlines",
                        JsonParser.toJson(deadlines)));
            }
        } catch (RuntimeException e) {
            // The calls made so far stand, each with its result; the model may
            // still ask for deadlines.
            log.warn("deadlines of what the search found not looked up: {}", e.getClass().getSimpleName());
        }
        try {
            int n = 0;
            java.util.Set<String> looked = new java.util.HashSet<>();
            for (LawTools.SearchHit h : hits) {
                if (n == FOUND_FINES) break;
                String part = Chunk.onlyPart(h.text());
                if (part == null || !looked.add(h.lawId() + " " + h.article() + " " + part)) continue;
                AnswerContract.PenaltyRange penalty =
                        lawTools.calculatePenalty(h.lawId(), h.article(), "individual", part, context);
                if (penalty == null) continue;
                Map<String, String> args = new LinkedHashMap<>();
                args.put("law", h.lawId());
                args.put("article", h.article());
                args.put("subject", "individual");
                args.put("part", part);
                String id = FOUND_PENALTY + (++n);
                calls.add(new AssistantMessage.ToolCall(id, "function", "calculatePenalty", JsonParser.toJson(args)));
                results.add(new ToolResponseMessage.ToolResponse(id, "calculatePenalty", JsonParser.toJson(penalty)));
            }
        } catch (RuntimeException e) {
            // As for the deadlines: what was looked up stands, the model may ask.
            log.warn("fines of what the search found not looked up: {}", e.getClass().getSimpleName());
        }
        AssistantMessage call = AssistantMessage.builder().content("").toolCalls(List.copyOf(calls)).build();
        ToolResponseMessage result = ToolResponseMessage.builder().responses(List.copyOf(results)).build();
        return List.of(asked, call, result);
    }

    /**
     * Server-sent events for perceived latency: first an "offer" event with
     * the question of a reviewed answer near the question, when there is one
     * (FaqService.Offered: its answer is the reader's to take, {@link #taken}),
     * a "progress" event as each
     * tool runs, one "found" event with what the search with the question
     * found, "draft" events with the answer's prose as the model writes it,
     * then one "answer" event with the validated answer, which takes the
     * draft's place. A draft holds no figure the tools did not return, and
     * stops where one would be (AnswerDraft): an amount shown and then
     * withdrawn has still been read. What "found" carries is the law's own
     * text, as the database holds it.
     */
    public Flux<ChatEvent> events(String question) {
        return events(question, null);
    }

    public Flux<ChatEvent> events(String question, String clientAddress) {
        return stream(tell -> answer(question, clientAddress, tell));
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
    static Flux<ChatEvent> stream(Function<Consumer<ChatEvent>, AnswerContract> work) {
        return Flux.<ChatEvent>create(sink -> {
            try {
                AnswerContract a = work.apply(sink::next);
                sink.next(ChatEvent.answer(a));
                sink.complete();
            } catch (RuntimeException e) {
                sink.error(e);
            }
        }).subscribeOn(Schedulers.boundedElastic(), false);
    }

    /** A closed client connection must not fail the question. */
    private static void send(Consumer<ChatEvent> tell, ChatEvent event) {
        try {
            tell.accept(event);
        } catch (RuntimeException ignored) {
            // as ToolLedger.step
        }
    }

    /**
     * Why the answer will be refused whatever the model writes next, or null.
     * Asked once a draft is held (AnswerDraft), of what the model has
     * finished writing, after the repairs the answer gets (cut back, a copy
     * of the question or of the rules dropped): a figure in a text the answer
     * will not keep stops nothing. Only with answer-limits: held to the
     * schema the server's reply is the answer and nothing follows it, no tool
     * call and no round after (README item 39). Without it the model may
     * still call a tool, and what it wrote before is not the answer.
     */
    String refusedAlready(AnswerDraft draft, String question, ToolLedger ledger) {
        if (!answerLimits || !draft.held()) return null;
        return AnswerValidator.proseProblem(AnswerValidator.withoutCopies(cutBack(draft.settled()), question), ledger);
    }

    /** The model stopped because it reached max-tokens, not because it had finished. */
    static boolean cutShort(String finishReason) {
        return "length".equalsIgnoreCase(finishReason);
    }

    /**
     * How often the page is sent the draft while the model writes: some
     * three words a time at Ollama's 14 tokens a second, and a few events a
     * second, not one a token.
     */
    static final long DRAFT_EVERY_NANOS = 200_000_000L;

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

    /** One server-sent event: {@code type} is "offer", "progress", "found", "draft" or "answer". */
    public record ChatEvent(String type, String step, List<LawTools.SearchHit> hits, AnswerDraft.Draft draft,
                            FaqService.Offered offer, AnswerContract answer) {
        static ChatEvent progress(String step) { return new ChatEvent("progress", step, null, null, null, null); }

        static ChatEvent found(List<LawTools.SearchHit> hits) {
            return new ChatEvent("found", null, List.copyOf(hits), null, null, null);
        }

        static ChatEvent draft(AnswerDraft.Draft d) { return new ChatEvent("draft", null, null, d, null, null); }

        static ChatEvent offer(FaqService.Offered o) { return new ChatEvent("offer", null, null, null, o, null); }

        static ChatEvent answer(AnswerContract a) { return new ChatEvent("answer", null, null, null, null, a); }
    }

    public static class ModelUnavailableException extends RuntimeException {
        ModelUnavailableException(Throwable cause) { super("model call failed", cause); }
    }
}
