package mn.police.assistant.tools;

import mn.police.assistant.chat.AnswerContract.Deadline;
import mn.police.assistant.chat.AnswerContract.PenaltyRange;
import mn.police.assistant.retrieval.ChunkRepository;
import mn.police.assistant.retrieval.HybridRetriever;
import mn.police.assistant.review.ReviewController;
import mn.police.assistant.review.ReviewRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tools against a loaded database (init.sql + 002–007, embed_load.py run),
 * as the backend's role: the login (a superuser, as the compose db's traffic
 * is) switches every connection to traffic_app, so a read its grants
 * (007_app_role.sql) do not cover fails here, not in production.
 *   IT_DB_URL=jdbc:postgresql://127.0.0.1:55432/traffic mvn test
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
class ToolsDbTest {

    static HikariDataSource ds;
    static JdbcClient jdbc;

    @BeforeAll
    static void db() {
        ds = new HikariDataSource();
        ds.setJdbcUrl(System.getenv("IT_DB_URL"));
        ds.setUsername(System.getenv().getOrDefault("IT_DB_USER", "traffic"));
        ds.setPassword(System.getenv().getOrDefault("IT_DB_PASSWORD", "traffic"));
        ds.setConnectionInitSql("SET SESSION AUTHORIZATION traffic_app");
        ds.setMaximumPoolSize(2);
        jdbc = JdbcClient.create(ds);
    }

    @AfterAll
    static void close() { ds.close(); }

    static LawTools law(boolean gate) {
        return new LawTools(new HybridRetriever(new ChunkRepository(jdbc), null), new PenaltyRepository(jdbc), gate, false);
    }

    @Test
    void drunkDrivingPartFiveWasUnreachableByExactMatch() {
        // The fine for part 5 is stored under its last item, 5.3.
        assertThat(jdbc.sql("SELECT count(*) FROM penalty WHERE law_id='zorchil' "
                + "AND article='14.7' AND part='5'").query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM penalty WHERE law_id='zorchil' "
                + "AND article='14.7' AND part='5.3'").query(Integer.class).single()).isPositive();
    }

    @Test
    void drunkDrivingIsServedWithLicenceAndDetention() {
        for (String part : List.of("5", "5.3", "14.7.5")) {
            PenaltyRange p = law(false).calculatePenalty("zorchil", "14.7", "individual", part, null);
            assertThat(p).as("part %s", part).isNotNull();
            assertThat(p.unitsMin()).isEqualTo(400);
            assertThat(p.unitsMax()).isEqualTo(400);
            assertThat(p.mntMax()).isEqualTo(400_000L);
            // 5.3 does not name "хүнийг", so the parser tagged it unknown.
            assertThat(p.subject()).isEqualTo("unknown");
            assertThat(p.licenceDeprived()).isTrue();
            assertThat(p.licenceMonthsMin()).isEqualTo(12);
            assertThat(p.licenceMonthsMax()).isEqualTo(12);
            assertThat(p.detentionDaysMin()).isEqualTo(7);
            assertThat(p.detentionDaysMax()).isEqualTo(30);
        }
    }

    @Test
    void partOneDoesNotSwallowPartsTenToNineteen() {
        PenaltyRange p1 = law(false).calculatePenalty("zorchil", "14.7", "individual", "1", null);
        assertThat(p1).isNotNull();
        assertThat(p1.unitsMax()).isEqualTo(400);
        // Part 10's item 10.3 is a different offence (unregistered vehicle).
        PenaltyRange p10 = law(false).calculatePenalty("zorchil", "14.7", "individual", "10", null);
        assertThat(p10).isNotNull();
        assertThat(p10.unitsMax()).isEqualTo(50);
    }

    @Test
    void gateOnServesNothingUntilAnOfficialSignsOff() {
        assertThat(law(true).calculatePenalty("zorchil", "14.7", "individual", "5", null)).isNull();
        assertThat(new ProcedureTools(new ProcedureRepository(jdbc), true).getDeadlines("appeal", null, null)).isEmpty();
    }

    @Test
    void appealDeadlinesDefaultToTheTrafficPath() {
        List<Deadline> d = new ProcedureTools(new ProcedureRepository(jdbc), false).getDeadlines("appeal", null, null);
        assertThat(d).isNotEmpty();
        assertThat(d).allSatisfy(x -> assertThat(x.chunkId()).startsWith("zorchil_shalgan:"));
        assertThat(d.get(0).value()).isEqualTo(5);
        assertThat(d.get(0).dayBasis()).isEqualTo("working");
        assertThat(d).allSatisfy(x -> assertThat(x.id()).isNotNull());

        List<Deadline> civil = new ProcedureTools(new ProcedureRepository(jdbc), false).getDeadlines("appeal", "irgenii_heregt", null);
        assertThat(civil).isNotEmpty()
                .allSatisfy(x -> assertThat(x.chunkId()).startsWith("irgenii_heregt:"));
    }

    @Test
    void theKindsOfDeadlineAProvisionSetsLeaveOutOtherAndTheCivilCode() {
        ProcedureTools tools = new ProcedureTools(new ProcedureRepository(jdbc), false);
        // 7.7, the appeal against a penalty, sets one; 1.12 sets an appeal and
        // a window of kind "other"; 13.3 one of "other" only.
        assertThat(tools.kindsIn(List.of("zorchil_shalgan:7.7", "zorchil_shalgan:1.12", "zorchil:13.3")))
                .containsExactly("appeal");
        assertThat(tools.kindsIn(List.of("zorchil:13.3"))).isEmpty();
        // The civil code's appeal windows are not the traffic path (as getDeadlines without a law).
        String civil = jdbc.sql("SELECT chunk_id FROM deadline WHERE law_id = 'irgenii_heregt' AND kind = 'appeal' LIMIT 1")
                .query(String.class).single();
        assertThat(tools.kindsIn(List.of(civil))).isEmpty();
        assertThat(tools.kindsIn(List.of())).isEmpty();
        assertThat(new ProcedureTools(new ProcedureRepository(jdbc), true).kindsIn(List.of("zorchil_shalgan:7.7")))
                .as("gate on, nothing signed off").isEmpty();
    }

    @Test
    void reviewDeskShowsTheSanctionsTheOfficialSignsOff() {
        var developer = org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                .authenticated("dev", null, List.of(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_QA")));
        List<ReviewRepository.QueueRow> rows = new ReviewController(new ReviewRepository(jdbc)).queue("penalty", 500, developer);
        assertThat(rows).isNotEmpty();
        assertThat(rows).allSatisfy(r -> assertThat(r.kind()).isEqualTo("penalty"));
        String detail = jdbc.sql("SELECT detail FROM review_queue WHERE kind='penalty' "
                + "AND law_id='zorchil' AND article='14.7' AND part='5.3'")
                .query(String.class).single();
        assertThat(detail).contains("жолоодох эрх хасах: 12 сар").contains("баривчлах: 7–30 хоног");
    }
}
