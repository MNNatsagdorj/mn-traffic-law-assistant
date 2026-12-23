package mn.police.assistant.law;

import com.zaxxer.hikari.HikariDataSource;
import mn.police.assistant.law.LawBooks.FineArticle;
import mn.police.assistant.law.LawBooks.FineBook;
import mn.police.assistant.law.LawBooks.FinePart;
import mn.police.assistant.law.LawBooks.RuleBook;
import mn.police.assistant.law.LawRepository.Law;
import mn.police.assistant.tools.PenaltyRepository;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The law list, the rules and the fines against a loaded database, as the
 * backend's own role (traffic_app, 007_app_role.sql): what the citizen site
 * links an answer to and shows in its Дүрэм and Торгууль tabs.
 *   IT_DB_URL=jdbc:postgresql://127.0.0.1:5432/traffic mvn test
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
class LawDbTest {

    static HikariDataSource ds;
    static LawRepository laws;
    static final List<String> FINES = List.of("zorchil:14.7", "zorchil:11.15", "zorchil:14.4", "zorchil:14.5", "zorchil:14.6");

    static LawBooks books(boolean gate) {
        JdbcClient jdbc = JdbcClient.create(ds);
        return new LawBooks(new ProvisionRepository(jdbc), new PenaltyRepository(jdbc), gate, "durem", FINES);
    }

    @BeforeAll
    static void db() {
        ds = new HikariDataSource();
        ds.setJdbcUrl(System.getenv("IT_DB_URL"));
        ds.setUsername(System.getenv().getOrDefault("IT_DB_USER", "traffic"));
        ds.setPassword(System.getenv().getOrDefault("IT_DB_PASSWORD", "traffic"));
        ds.setConnectionInitSql("SET SESSION AUTHORIZATION traffic_app");
        ds.setMaximumPoolSize(1);
        laws = new LawRepository(JdbcClient.create(ds));
    }

    @AfterAll
    static void close() { ds.close(); }

    @Test
    void everyLawOfTheCorpusHasANameAPageAndADate() {
        List<Law> all = laws.list();
        assertThat(all).extracting(Law::id).contains("zorchil", "zorchil_shalgan", "durem", "zamiin_ab");
        assertThat(all).extracting(Law::id).isSorted();
        assertThat(all).allSatisfy(l -> {
            assertThat(l.nameMn()).isNotBlank();
            assertThat(l.sourceUrl()).startsWith("https://legalinfo.mn/");
            assertThat(l.fetchedAt()).isNotNull();
        });
        // Every law a chunk belongs to is in the list: a citation always resolves.
        JdbcClient jdbc = JdbcClient.create(ds);
        assertThat(jdbc.sql("SELECT DISTINCT law_id FROM chunk").query(String.class).list())
                .isSubsetOf(all.stream().map(Law::id).toList());
    }

    @Test
    void theRulesComeBackWholeChapterByChapter() {
        RuleBook book = books(true).rules();
        JdbcClient jdbc = JdbcClient.create(ds);
        List<String> stored = jdbc.sql("SELECT DISTINCT article FROM chunk WHERE law_id='durem' AND in_force_to IS NULL")
                .query(String.class).list();

        assertThat(book.chapters()).hasSize(27);
        assertThat(book.chapters()).allSatisfy(c -> assertThat(c.heading()).isNotBlank());
        List<String> listed = book.chapters().stream().flatMap(c -> c.clauses().stream())
                .map(LawBooks.Clause::article).toList();
        assertThat(listed).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(stored);
        List<String> sorted = new ArrayList<>(listed);
        sorted.sort(LawBooks.NUMBERED);
        assertThat(listed).isEqualTo(sorted);
        // Chapter one first, "Арван хоёр" holds chapter twelve's clauses.
        assertThat(book.chapters().get(0).clauses().get(0).article()).isEqualTo("1.1");
        assertThat(book.chapters().get(11).clauses()).allSatisfy(c -> assertThat(c.article()).startsWith("12."));

        book.chapters().forEach(c -> c.clauses().forEach(clause -> {
            assertThat(clause.text()).as(clause.article()).startsWith(clause.article() + ".");
            assertThat(clause.text()).as(clause.article()).doesNotContain(" > " + clause.article());
        }));
        // 1.2 is stored in seven chunks and comes back as one clause, every item in order.
        String terms = book.chapters().get(0).clauses().get(1).text();
        assertThat(terms).contains("1.2.1.", "1.2.11.", "1.2.53.");
        assertThat(terms.indexOf("1.2.11.")).isLessThan(terms.indexOf("1.2.23."));
    }

    @Test
    void theFinesListEveryPartAndEverySanctionOfTheTrafficArticles() {
        FineBook book = books(false).fines();
        JdbcClient jdbc = JdbcClient.create(ds);
        assertThat(book.gated()).isFalse();
        assertThat(book.mntPerUnit()).isEqualTo(1000);
        assertThat(book.articles()).extracting(a -> a.lawId() + ":" + a.article()).containsExactlyElementsOf(FINES);

        for (FineArticle a : book.articles()) {
            assertThat(a.title()).as(a.article()).startsWith(a.article() + " д");
            List<Integer> numbers = a.parts().stream().map(p -> Integer.parseInt(p.part())).toList();
            assertThat(numbers).as(a.article()).isSorted().doesNotHaveDuplicates();
            assertThat(a.parts()).as(a.article()).allSatisfy(p -> {
                assertThat(p.text()).as(a.article() + " " + p.part()).isNotNull().startsWith(p.part() + ".");
                assertThat(p.text()).doesNotContain("дугаар зүйл.").doesNotContain("дүгээр зүйл.");
                p.sanctions().forEach(s -> {
                    assertThat(s.part().split("\\.")[0]).isEqualTo(p.part());
                    assertThat(s.mnt()).isEqualTo(s.units() * 1000L);
                });
            });
            Integer rows = jdbc.sql("SELECT count(*) FROM penalty WHERE law_id=:l AND article=:a AND rejected_at IS NULL")
                    .param("l", a.lawId()).param("a", a.article()).query(Integer.class).single();
            assertThat(a.parts().stream().mapToInt(p -> p.sanctions().size()).sum()).as(a.article()).isEqualTo(rows);
        }
        FineArticle traffic = book.articles().get(0);
        assertThat(traffic.parts().size()).isGreaterThanOrEqualTo(61);
        FinePart drunk = traffic.parts().stream().filter(p -> p.part().equals("55")).findFirst().orElseThrow();
        assertThat(drunk.text()).startsWith("55.Тээврийн хэрэгсэл жолоодох эрхгүй");
        assertThat(drunk.sanctions()).extracting(LawBooks.Sanction::mnt).containsExactly(20_000L, 200_000L);
    }

    @Test
    void withTheGateOnlyAmountsAnOfficialSignedOffAreListed() {
        FineBook book = books(true).fines();
        assertThat(book.gated()).isTrue();
        assertThat(book.articles()).isNotEmpty();
        book.articles().forEach(a -> a.parts().forEach(p ->
                assertThat(p.sanctions()).allSatisfy(s -> assertThat(s.verified()).isTrue())));
    }
}
