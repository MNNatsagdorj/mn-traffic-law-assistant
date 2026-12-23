package mn.police.assistant.chat;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ScriptGuardTest {

    /** Written by the model on 2026-12-23, and the fixed texts the backend serves. */
    static final String[] MONGOLIAN = {
            "Согтуугаар жолоо барьсан тохиолдолд хүнийг хорин нэгжтэй тэнцэх хэмжээний төгрөгөөр, "
                    + "хуулийн этгээдийг хоёр зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
            "Уучлаарай, энэ асуултад найдвартай хариулах хангалттай хууль зүйн үндэслэл олдсонгүй.",
            "Замын цагдаагийн байгууллагад шууд хандана уу.",
            "Энэ үйлчилгээ нь Цагдаагийн байгууллагын албан ёсны үйлчилгээ биш бөгөөд хуулийн зөвлөгөө "
                    + "өгөхгүй. Торгуулийн хэмжээ нь хуулийн эх бичвэрт үндэслэсэн тооцоолол бөгөөд эцсийн "
                    + "шийдвэрийг эрх бүхий албан тушаалтан, эсхүл шүүх гаргана.",
            "а) торгууль төлөх; б) гомдол гаргах; в) шүүхэд хандах.",
            "Ажлын 5 өдрийн дотор, зардалгүй",
            "мэдэхгүй",
    };

    @Test
    void mongolianPasses() {
        for (String s : MONGOLIAN) assertThat(ScriptGuard.problem(s)).as(s).isNull();
    }

    @Test
    void namesAbbreviationsAndLinksPass() {
        assertThat(ScriptGuard.problem("Toyota Land Cruiser машинаар осол гаргасан.")).isNull();
        assertThat(ScriptGuard.problem("Мэдэгдлийг SMS-ээр, e-Mongolia системээр авна.")).isNull();
        assertThat(ScriptGuard.problem("Бүрэн эхийг https://legalinfo.mn/mn/detail?lawId=12695 хаягаас уншина уу."))
                .isNull();
        assertThat(ScriptGuard.problem("legalinfo.mn сайтаас уншина уу.")).isNull();
        assertThat(ScriptGuard.problem("info@police.gov.mn хаягаар бичнэ.")).isNull();
    }

    @Test
    void russianIsCaughtByItsFunctionWords() {
        assertThat(ScriptGuard.problem("Вы можете подать жалобу на постановление.")).isEqualTo("Russian words");
        // One stray word is not a drift.
        assertThat(ScriptGuard.problem("Төлбөрөө төлөөгүй бол не мэдэгдэл ирнэ.")).isNull();
    }

    @Test
    void longCyrillicWithoutMongolianLettersIsCaught() {
        String russian = "Водитель, управлявший транспортным средством в состоянии алкогольного опьянения, "
                + "подвергается штрафу в размере четырехсот единиц и лишению права управления транспортным "
                + "средством сроком на один год. Постановление обжалуется в суде. Решение принимается "
                + "уполномоченным должностным лицом.";
        assertThat(ScriptGuard.problem(russian)).isEqualTo("Russian words");
        // Without its common words, the letters still give it away.
        String noCommonWords = russian.replace(" в ", " ").replace(" на ", " ").replace(" размере ", " ");
        assertThat(ScriptGuard.problem(noCommonWords)).isEqualTo("Cyrillic without ө or ү");
        // One common word in a short sentence without ө or ү.
        assertThat(ScriptGuard.problem("Вы можете обжаловать постановление.")).isEqualTo("Russian words");
    }

    @Test
    void englishAndLatinMongolianAreCaught() {
        assertThat(ScriptGuard.problem("You can file an appeal within five working days."))
                .isEqualTo("4 Latin words in a row");
        assertThat(ScriptGuard.problem("Gomdol: appeal, torguuli: fine, shuukh: court, tsagdaa: police."))
                .isEqualTo("mostly Latin letters");
        assertThat(ScriptGuard.problem("Гомдол гаргах. You may also contact the police directly."))
                .isNotNull();
        assertThat(ScriptGuard.problem("Гомдол гаргах эрхтэй бөгөөд энэ тухай хуульд дэлгэрэнгүй заасан. "
                + "You may also contact them.")).isEqualTo("4 Latin words in a row");
        assertThat(ScriptGuard.problem("Ta torguuliig tolj bolno, esvel gomdol gargana.")).isNotNull();
    }

    @Test
    void otherScriptsAreCaught() {
        assertThat(ScriptGuard.problem("Торгууль 酒后驾驶")).isEqualTo("letters of the han script");
        assertThat(ScriptGuard.problem("음주운전 торгууль")).isEqualTo("letters of the hangul script");
        assertThat(ScriptGuard.problem("ᠮᠣᠩᠭᠣᠯ бичиг")).isEqualTo("letters of the mongolian script");
    }

    @Test
    void emptyIsNotADrift() {
        assertThat(ScriptGuard.problem(null)).isNull();
        assertThat(ScriptGuard.problem("  ")).isNull();
        assertThat(ScriptGuard.problem("14.7, 400 000 ₮")).isNull();
    }
}
