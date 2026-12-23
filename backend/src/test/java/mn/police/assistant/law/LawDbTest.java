package mn.police.assistant.law;

import com.zaxxer.hikari.HikariDataSource;
import mn.police.assistant.law.LawRepository.Law;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The law list against a loaded database, as the backend's own role
 * (traffic_app, 007_app_role.sql): what the citizen site links an answer to.
 *   IT_DB_URL=jdbc:postgresql://127.0.0.1:5432/traffic mvn test
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
class LawDbTest {

    static HikariDataSource ds;
    static LawRepository laws;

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
}
