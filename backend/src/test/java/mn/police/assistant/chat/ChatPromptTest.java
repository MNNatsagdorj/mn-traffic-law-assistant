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
 * fills in anyway (the disclaimer, a citation's law and article), and it is
 * asked to be short: each word is time, minutes of it on a CPU.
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

        assertThat(names(schema.get("properties"))).doesNotContain("disclaimer")
                .contains("situationSummary", "immediateSteps", "options", "penalty", "deadlines",
                        "citations", "confidence", "escalation");
        assertThat(schema.get("required").toString()).doesNotContain("disclaimer");
        JsonNode citation = schema.at("/properties/citations/items");
        assertThat(names(citation.get("properties"))).containsExactlyInAnyOrder("chunkId", "whyRelevant");
        // The rest of Spring AI's instructions are kept as they were.
        assertThat(format).startsWith(converter.getFormat().substring(0, converter.getFormat().indexOf("```")));
        // Compact: fewer tokens to read than the pretty-printed original.
        assertThat(format.length()).isLessThan(converter.getFormat().length() * 3 / 4);
    }

    @Test
    void anAnswerWithoutTheDroppedFieldsStillParsesAndIsCompletedByTheService() {
        var converter = new BeanOutputConverter<>(AnswerContract.class);
        AnswerContract a = converter.convert("""
                {"situationSummary":"Осол гарсан.","immediateSteps":[],"options":[],"penalty":null,
                 "deadlines":[],"citations":[{"chunkId":"zorchil:14.7:5","whyRelevant":"Хамаарна."}],
                 "confidence":"MEDIUM","escalation":null}""");
        assertThat(a.disclaimer()).isNull();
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
    void theSystemPromptAsksForAShortAnswerAndLeavesTheDisclaimerToTheService() {
        String system = ChatService.systemPrompt(false, true);
        assertThat(system).contains("ТОВЧ бичнэ").contains("immediateSteps 4 хүртэл").contains("options 3 хүртэл")
                .contains("анхааруулга бичихгүй").doesNotContain(LawTools.DISCLAIMER_MN).doesNotContain("%s")
                .endsWith("/no_think");
        assertThat(ChatService.systemPrompt(true, false)).doesNotContain("/no_think");
    }
}
