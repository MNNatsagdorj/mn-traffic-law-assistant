package mn.police.assistant.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import mn.police.assistant.tools.LawTools;
import org.junit.jupiter.api.Test;
import org.springframework.ai.converter.BeanOutputConverter;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the model is asked to write. It is not asked to write what the service
 * fills in anyway (the disclaimer, the penalty and deadlines, a citation's law,
 * article and quote), and it is asked to be short: each word is time, minutes
 * of it on a CPU.
 */
class ChatPromptTest {

    static final ObjectMapper M = new ObjectMapper();

    static JsonNode schemaIn(String format) throws Exception {
        // The schema is the last fenced block ("Remove the ```json markdown" comes before it).
        int close = format.lastIndexOf("```");
        int open = format.lastIndexOf("```", close - 1) + 3;
        return M.readTree(format.substring(open, close));
    }

    static List<String> names(JsonNode node) {
        List<String> out = new ArrayList<>();
        node.fieldNames().forEachRemaining(out::add);
        return out;
    }

    @Test
    void theModelIsNotAskedForWhatTheServiceFillsIn() throws Exception {
        var converter = new BeanOutputConverter<>(AnswerContract.class);
        String format = ChatService.modelFormat(converter);
        JsonNode schema = schemaIn(format);

        // In the order the answer is read, not alphabetically: the model writes
        // them in the order shown. No disclaimer: the service fills it in.
        assertThat(names(schema.get("properties"))).containsExactly("situationSummary", "immediateSteps",
                "options", "penalty", "deadlines", "citations", "confidence", "escalation");
        // The penalty and deadlines are the service's: optional, and cut down to
        // the cue that makes the model look things up first.
        assertThat(M.convertValue(schema.get("required"), List.class)).containsExactly(
                "situationSummary", "immediateSteps", "options", "citations", "confidence", "escalation");
        assertThat(names(schema.at("/properties/penalty/properties"))).containsExactly("unitsMin", "unitsMax");
        assertThat(names(schema.at("/properties/deadlines/items/properties"))).containsExactly("id");
        JsonNode option = schema.at("/properties/options/items");
        assertThat(names(option.get("properties"))).containsExactly(
                "labelMn", "descriptionMn", "costMn", "deadlineId", "citationChunkIds");
        // "No deadline" can be written as null, not only as a number.
        assertThat(option.at("/properties/deadlineId/type").toString()).isEqualTo("[\"integer\",\"null\"]");
        JsonNode citation = schema.at("/properties/citations/items");
        // The part is the model's to name (AnswerValidator.partIn keeps it only when the text has it).
        assertThat(names(citation.get("properties"))).containsExactly("chunkId", "part", "whyRelevant");
        // Asked to be short where it is written: a length, no words the model would copy.
        assertThat(citation.at("/properties/whyRelevant").has("description")).isFalse();
        assertThat(citation.at("/properties/whyRelevant/maxLength").asInt()).isEqualTo(ChatService.WHY_ASKED)
                .isLessThan(AnswerValidator.WHY_CHARS);
        // The rest of Spring AI's instructions are kept as they were.
        assertThat(format).startsWith(converter.getFormat().substring(0, converter.getFormat().indexOf("```")));
        // Compact: fewer tokens to read than the pretty-printed original.
        assertThat(format.length()).isLessThan(converter.getFormat().length() * 3 / 4);
    }

    @Test
    void anAnswerWithoutTheDroppedFieldsStillParsesAndIsCompletedByTheService() {
        var converter = new BeanOutputConverter<>(AnswerContract.class);
        AnswerContract a = converter.convert("""
                {"situationSummary":"Осол гарсан.","immediateSteps":[],
                 "options":[{"labelMn":"Гомдол","descriptionMn":"…","costMn":"…","deadlineId":null,
                             "citationChunkIds":["zorchil:14.7:5"]}],
                 "citations":[{"chunkId":"zorchil:14.7:5","whyRelevant":"Хамаарна."}],
                 "confidence":"MEDIUM","escalation":null}""");
        assertThat(a.disclaimer()).isNull();
        assertThat(a.penalty()).isNull();
        assertThat(a.deadlines()).isNull();
        assertThat(a.options().get(0).deadlineId()).isNull();
        assertThat(a.withDisclaimer(LawTools.DISCLAIMER_MN).disclaimer()).isEqualTo(LawTools.DISCLAIMER_MN);
        var ledger = new ToolLedger(null);
        ledger.sawChunk("zorchil:14.7:5", "14.7 дугаар зүйл. Замын хөдөлгөөний аюулгүй байдлын тухай хууль зөрчих\n"
                + "5.Жолооч согтууруулах ундаа хэрэглэсэн бол ...");
        var served = AnswerValidator.asRecorded(a.citations().get(0), ledger);
        assertThat(served.lawId()).isEqualTo("zorchil");
        assertThat(served.article()).isEqualTo("14.7");
        assertThat(served.quote()).isEqualTo("5.Жолооч согтууруулах ундаа хэрэглэсэн бол ...");
    }

    @Test
    void aModelCannotMarkItsOwnAnswerReviewed() {
        // Not shown the field, and cleared if it writes one anyway.
        assertThat(ChatService.FORMAT).doesNotContain("reviewed");
        AnswerContract a = new BeanOutputConverter<>(AnswerContract.class).convert("""
                {"situationSummary":"Б ангиллаар суудлын автомашин жолоодно.","immediateSteps":[],"options":[],
                 "citations":[{"chunkId":"durem:2.1","whyRelevant":null}],
                 "confidence":"MEDIUM","escalation":null,
                 "reviewed":{"faqId":1,"question":"Б ангилал?"}}""");
        assertThat(a.reviewed()).isNotNull();
        var ledger = new ToolLedger(null);
        ledger.sawChunk("durem:2.1", "2.1. “B” ангиллын үнэмлэхээр суудлын автомашин жолоодно.");
        var r = AnswerValidator.validate(a, ledger);
        assertThat(r.ok()).as(r.reason()).isTrue();
        assertThat(r.answer().reviewed()).isNull();
    }

    @Test
    void theSystemPromptAsksForAShortAnswerAndLeavesTheDisclaimerToTheService() {
        String system = ChatService.systemPrompt(false, true);
        assertThat(system).contains("ТОВЧ бичнэ").contains("immediateSteps 4 хүртэл").contains("options 3 хүртэл")
                .contains("анхааруулга бичихгүй").doesNotContain(LawTools.DISCLAIMER_MN).doesNotContain("%s")
                .endsWith("/no_think");
        // The sanctions are the service's to add; the rules no longer ask the model to copy them.
        assertThat(system).contains("та тэдгээрийг JSON-д бичихгүй").contains("үгүй бол null")
                .doesNotContain("яг хуулж");
        // An option that costs nothing, or nothing known, has no cost: the 4B
        // wrote "0 төгрөг", which no tool returns (README item 43). The words
        // it is not to write are not shown it: it copies an example.
        assertThat(system).contains("зардал нь тодорхойгүй бол costMn-д тоо").contains("бичихгүй, null үлдээнэ")
                .doesNotContain("0 төгрөг");
        assertThat(ChatService.systemPrompt(true, false)).doesNotContain("/no_think");
    }

    @Test
    void aQuestionOfFactGetsTheAnswerAloneAndTheModelStartsFromTheServicesSearch() {
        String system = ChatService.systemPrompt(false, true);
        // Two kinds of question: a fact is answered in the summary, with no
        // steps or options made up; something that happened gets them.
        assertThat(system).contains("МЭДЭЭЛЭЛ асуусан бол").contains("1–2 өгүүлбэрээр ШУУД хариулж")
                .contains("immediateSteps, options-ыг хоосон []").contains("Алхам, сонголт зохиохгүй")
                .contains("НӨХЦӨЛ БАЙДАЛ тохиолдсон бол");
        // The search with the question is done (ChatService.conversation): the
        // model searches again only when it is not enough, and adds nothing.
        assertThat(system).contains("Систем асуултаар нь нэг удаа хайж")
                .contains("Асуултад байхгүй зүйл нэмж хайхгүй");
    }

    @Test
    void theFormatIsInTheSystemPromptSoTheModelServerReadsItOnce() throws Exception {
        String system = ChatService.systemPrompt(false, true);
        // Whole, after the rules and before Qwen3's switch.
        assertThat(system).contains(ChatService.FORMAT);
        assertThat(system.indexOf(ChatService.FORMAT)).isGreaterThan(system.indexOf("ТОВЧ бичнэ"));
        assertThat(system.substring(system.indexOf(ChatService.FORMAT) + ChatService.FORMAT.length()))
                .isEqualTo("\n/no_think");
        assertThat(ChatService.systemPrompt(true, false)).endsWith(ChatService.FORMAT);
        // The schema in it is the one the model is shown.
        assertThat(names(schemaIn(system).at("/properties/citations/items/properties")))
                .containsExactlyInAnyOrder("chunkId", "part", "whyRelevant");
        assertThat(system).contains("part-д хамаарах хэсгийн дугаарыг");
    }

    @Test
    void theSchemaAServerIsHeldToIsTheModelsWithALimitOnEveryTextAndList() throws Exception {
        var converter = new BeanOutputConverter<>(AnswerContract.class);
        JsonNode limited = ChatService.limitedSchema(converter);
        JsonNode shown = ChatService.modelSchema(converter);
        // The same fields, in the same order, as the model is shown.
        assertThat(names(limited.get("properties"))).isEqualTo(names(shown.get("properties")));
        assertThat(limited.get("required")).isEqualTo(shown.get("required"));
        assertThat(limited.at("/properties/situationSummary/maxLength").asInt()).isEqualTo(ChatService.SUMMARY_CHARS);
        assertThat(limited.at("/properties/immediateSteps/maxItems").asInt()).isEqualTo(ChatService.MAX_STEPS);
        assertThat(limited.at("/properties/immediateSteps/items/maxLength").asInt()).isEqualTo(ChatService.STEP_CHARS);
        JsonNode option = limited.at("/properties/options/items/properties");
        assertThat(option.at("/descriptionMn/maxLength").asInt()).isEqualTo(ChatService.DESCRIPTION_CHARS);
        assertThat(option.at("/citationChunkIds/maxItems").asInt()).isEqualTo(ChatService.MAX_OPTION_CITATIONS);
        assertThat(limited.at("/properties/citations/items/properties/whyRelevant/maxLength").asInt())
                .isEqualTo(ChatService.WHY_ASKED);
        // Held to a string, the model writes one: "INSUFFICIENT", "NO".
        assertThat(limited.at("/properties/escalation/type").toString()).isEqualTo("[\"string\",\"null\"]");
        // Every text and every list of the answer has its limit.
        List<String> unbounded = new ArrayList<>();
        unbounded(limited, "", unbounded);
        assertThat(unbounded).isEmpty();
        // A chunk id is not cut: the longest in the corpus is 26 characters.
        assertThat(ChatService.ID_CHARS).isGreaterThan(26);
        // What the model is shown is unchanged: the limits are the server's to keep.
        assertThat(shown.at("/properties/situationSummary/maxLength").isMissingNode()).isTrue();
        assertThat(ChatService.answerFormat().getJsonSchema().getSchema()).containsKey("properties");
    }

    /** The paths of the strings with no maxLength and the arrays with no maxItems, but enums. */
    static void unbounded(JsonNode node, String path, List<String> out) {
        String type = node.path("type").isArray() ? node.path("type").get(0).asText() : node.path("type").asText();
        if (type.equals("string") && !node.has("maxLength") && !node.has("enum")) out.add(path);
        if (type.equals("array") && !node.has("maxItems")) out.add(path);
        node.path("properties").fields().forEachRemaining(e -> unbounded(e.getValue(), path + "/" + e.getKey(), out));
        if (node.has("items")) unbounded(node.get("items"), path + "[]", out);
    }

    @Test
    void aTextStoppedAtItsLimitIsCutBackToASentenceOrAWord() {
        // The last full sentence.
        String two = "Шийдвэрийг хүлээн авснаас хойш ажлын 5 өдрийн дотор гомдол гаргана. Гомдлоо бичгээр гар";
        assertThat(ChatService.cutBack(two, two.length()))
                .isEqualTo("Шийдвэрийг хүлээн авснаас хойш ажлын 5 өдрийн дотор гомдол гаргана.");
        // Before half the limit too: no sentence is shown cut.
        String early = "Торгууль ногдуулна. Согтуу жолоодоод баригдвал 14.7 дугаар зүйлийн 5 дахь хэсэг, 27.10 дугаар "
                + "зүйлийн 5 дахь хэсэг, 14.11 дугаар зүйлийн 4";
        assertThat(ChatService.cutBack(early, early.length())).isEqualTo("Торгууль ногдуулна.");
        // With none, the last whole word, and "…".
        String one = "Ослын дохионы гэрлээ асааж, ослын зогсолтын тэмдгийг тавьж, тээврийн хэрэгслийг хөдөлгө";
        assertThat(ChatService.cutBack(one, one.length()))
                .isEqualTo("Ослын дохионы гэрлээ асааж, ослын зогсолтын тэмдгийг тавьж, тээврийн хэрэгслийг…");
        // Shorter than the limit, or ending a sentence at it: as written.
        assertThat(ChatService.cutBack("Богино.", 300)).isEqualTo("Богино.");
        assertThat(ChatService.cutBack("Яг дууссан.", 11)).isEqualTo("Яг дууссан.");
        assertThat(ChatService.cutBack(null, 10)).isNull();

        String step = "Осолд өртсөн хүнд эмнэлгийн анхны тусламж үзүүлж, түргэн тусламж дуудах, цагдаад мэдэгдэх ба "
                + "хэргийн газрыг хамгаалж, гэрчүүдийн нэр, утасны дугаарыг тэмдэглэн авч, ослын газрын зургийг "
                + "бүх талаас нь авч, тээврийн хэрэгслийг хөдөлгө";
        assertThat(step.length()).isGreaterThan(ChatService.STEP_CHARS);
        AnswerContract cut = ChatService.cutBack(new AnswerContract(null, List.of(step.substring(0, ChatService.STEP_CHARS)),
                null, null, null, List.of(), AnswerContract.Confidence.HIGH, null, null));
        assertThat(cut.immediateSteps().get(0)).endsWith("…").hasSizeLessThanOrEqualTo(ChatService.STEP_CHARS + 1);
    }
}
