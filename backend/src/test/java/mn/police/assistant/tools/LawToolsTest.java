package mn.police.assistant.tools;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LawToolsTest {

    @Test
    void partIsNormalisedToThePrintedNumber() {
        assertThat(LawTools.normalizePart("14.7", null)).isNull();
        assertThat(LawTools.normalizePart("14.7", " ")).isNull();
        assertThat(LawTools.normalizePart("14.7", "5")).isEqualTo("5");
        assertThat(LawTools.normalizePart("14.7", "5.")).isEqualTo("5");
        assertThat(LawTools.normalizePart("14.7", "5.3")).isEqualTo("5.3");
        assertThat(LawTools.normalizePart("14.7", "14.7.5")).isEqualTo("5");
        assertThat(LawTools.normalizePart("14.7", "5 дахь хэсэг")).isEqualTo("5");
        assertThat(LawTools.normalizePart("12¹", "12^1.2")).isEqualTo("2");
        // Garbage matches nothing rather than widening to the whole article.
        assertThat(LawTools.normalizePart("14.7", "тав")).isEmpty();
    }

    @Test
    void aggregateKeepsTheLicenceBoundHonest() {
        var fixed = new PenaltyRepository.Row(400, true, 12, 12, 7, 30, false);
        var upTo = new PenaltyRepository.Row(500, true, null, 24, null, null, true);
        var plain = new PenaltyRepository.Row(50, false, null, null, null, null, true);

        var one = LawTools.aggregate(List.of(fixed), 1000, "unknown");
        assertThat(one.mntMin()).isEqualTo(400_000L);
        assertThat(one.licenceDeprived()).isTrue();
        assertThat(one.licenceMonthsMin()).isEqualTo(12);
        assertThat(one.licenceMonthsMax()).isEqualTo(12);
        assertThat(one.detentionDaysMin()).isEqualTo(7);
        assertThat(one.detentionDaysMax()).isEqualTo(30);

        // "up to 24 months" has no lower bound, so the combined one is unknown.
        var mixed = LawTools.aggregate(List.of(fixed, upTo, plain), 1000, "individual");
        assertThat(mixed.unitsMin()).isEqualTo(50);
        assertThat(mixed.unitsMax()).isEqualTo(500);
        assertThat(mixed.licenceMonthsMin()).isNull();
        assertThat(mixed.licenceMonthsMax()).isEqualTo(24);
        assertThat(mixed.verified()).isFalse();

        var none = LawTools.aggregate(List.of(plain), 1000, "individual");
        assertThat(none.licenceDeprived()).isFalse();
        assertThat(none.detentionDaysMax()).isNull();
        assertThat(none.verified()).isTrue();
    }
}
