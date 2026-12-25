package mn.police.assistant.chat;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PartialJsonTest {

    @Test
    void whatIsWrittenSoFarIsReadAndTheOpenStringNamed() {
        var r = PartialJson.parse("{\"situationSummary\":\"Та согтуу\",\"immediateSteps\":[\"Нэг.\",\"Хоё");
        assertThat(r.root().get("situationSummary").asText()).isEqualTo("Та согтуу");
        assertThat(r.root().get("immediateSteps").get(0).asText()).isEqualTo("Нэг.");
        assertThat(r.root().get("immediateSteps").get(1).asText()).isEqualTo("Хоё");
        assertThat(r.open()).isEqualTo("/immediateSteps/1");

        var options = PartialJson.parse("{\"options\":[{\"labelMn\":\"Гомдол\",\"descriptionMn\":\"Шийд");
        assertThat(options.open()).isEqualTo("/options/0/descriptionMn");
        assertThat(options.root().at("/options/0/labelMn").asText()).isEqualTo("Гомдол");
    }

    @Test
    void aKeyANumberOrAnEscapeCutOffIsLeftOutUntilWhole() {
        assertThat(PartialJson.parse("{\"situationSum").root().isEmpty()).isTrue();
        assertThat(PartialJson.parse("{\"a\":\"x\",\"deadlineId\":4").root().has("deadlineId")).isFalse();
        assertThat(PartialJson.parse("{\"a\":\"x\",\"deadlineId\":41,").root().get("deadlineId").asInt()).isEqualTo(41);
        assertThat(PartialJson.parse("{\"a\":\"гэж \\").root().get("a").asText()).isEqualTo("гэж ");
        assertThat(PartialJson.parse("{\"a\":\"\\u04").root().get("a").asText()).isEmpty();
        assertThat(PartialJson.parse("{\"a\":\"\\u04e9\\n\\\"б\\\"\"}").root().get("a").asText()).isEqualTo("ө\n\"б\"");
    }

    @Test
    void aWholeObjectHasNothingOpen() {
        var r = PartialJson.parse("```json\n{\"a\":[1,true,null,{\"b\":\"c\"}],\"d\":\"e\"}\n```");
        assertThat(r.open()).isNull();
        assertThat(r.root().get("a").size()).isEqualTo(4);
        assertThat(r.root().get("d").asText()).isEqualTo("e");
    }

    @Test
    void beforeTheObjectThereIsNothing() {
        assertThat(PartialJson.parse("").root().isEmpty()).isTrue();
        assertThat(PartialJson.parse(null).root().isEmpty()).isTrue();
        assertThat(PartialJson.parse("<think>\n{\"a\":\"b\"}").root().isEmpty()).isTrue();
        assertThat(PartialJson.parse("<think>x</think>{\"a\":\"b\"}").root().get("a").asText()).isEqualTo("b");
    }
}
