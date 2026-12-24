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
}
