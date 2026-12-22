package mn.police.assistant.review;

import mn.police.assistant.auth.ReviewerRepository;
import mn.police.assistant.auth.SecurityConfig;
import mn.police.assistant.review.ReviewController.Decision;
import mn.police.assistant.review.ReviewRepository.HistoryEvent;
import mn.police.assistant.review.ReviewRepository.QueueRow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static mn.police.assistant.review.ReviewDbTest.auth;
import static mn.police.assistant.review.ReviewDbTest.d;
import static mn.police.assistant.review.ReviewDbTest.shown;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The backend's database role (007_app_role.sql) against a real schema: the
 * review desk works within its grants, and what it must not do is refused.
 *
 * <p>Fixtures go in as the owner; then the test acts as traffic_app with
 * SET LOCAL SESSION AUTHORIZATION, which needs a superuser login (the compose
 * db's traffic is one). Each test is one transaction, rolled back.
 *
 *   IT_DB_URL=jdbc:postgresql://127.0.0.1:55432/traffic mvn test -Dtest=AppRoleDbTest
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
class AppRoleDbTest {

    static final String LAW = "t_role";
    final DriverManagerDataSource ds =
            new DriverManagerDataSource(System.getenv("IT_DB_URL"), "traffic", "traffic");
    final DataSourceTransactionManager txm = new DataSourceTransactionManager(ds);
    final JdbcClient jdbc = JdbcClient.create(ds);   // joins the test's transaction
    final ReviewController desk = new ReviewController(new ReviewRepository(jdbc));
    TransactionStatus tx;

    static final Authentication DEV = auth("t_dev", "QA");
    static final Authentication OFF = auth("t_off", "OFFICIAL");

    long p1, p2;

    @BeforeEach
    void fixturesThenActAsTheBackend() {
        tx = txm.getTransaction(new DefaultTransactionDefinition());
        jdbc.sql("INSERT INTO law (id, name_mn, source_url) VALUES (:l, 'Туршилтын хууль', 'https://legalinfo.mn/t')")
                .param("l", LAW).update();
        jdbc.sql("""
                INSERT INTO chunk (chunk_id, law_id, article, heading_path, text)
                VALUES ('t_role:0.1', :l, '0.1', '0.1 дүгээр зүйл. Туршилт',
                        '1.Туршилтын зөрчил гаргасан бол хүнийг зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.')
                """).param("l", LAW).update();
        p1 = penalty("1");
        p2 = penalty("2");
        for (String[] r : new String[][]{{"t_dev", "qa"}, {"t_off", "official"}}) {
            jdbc.sql("INSERT INTO reviewer (username, display_name, role, password_hash) VALUES (:u, :n, :r, '$2a$10$x')")
                    .param("u", r[0]).param("n", "Name " + r[0]).param("r", r[1]).update();
        }
        jdbc.sql("SET LOCAL SESSION AUTHORIZATION traffic_app").update();
    }

    long penalty(String part) {
        return jdbc.sql("""
                INSERT INTO penalty (chunk_id, law_id, article, part, subject, unit_count, raw_excerpt)
                VALUES ('t_role:0.1', :l, '0.1', :p, 'individual', 100, 'зуун нэгжтэй') RETURNING id
                """).param("l", LAW).param("p", part).query(Long.class).single();
    }

    @AfterEach
    void rollback() {
        txm.rollback(tx);
    }

    /** The database's own words for a refused statement, or "(not refused)". */
    String refusal(String sql) {
        Object sp = tx.createSavepoint();
        try {
            jdbc.sql(sql).update();
            return "(not refused)";
        } catch (RuntimeException e) {
            return NestedExceptionUtils.getMostSpecificCause(e).getMessage();
        } finally {
            tx.rollbackToSavepoint(sp);
        }
    }

    @Test
    void theDeskWorksWithinTheRolesGrants() {
        assertThat(jdbc.sql("SELECT session_user || ' ' || current_user").query(String.class).single())
                .isEqualTo("traffic_app traffic_app");

        // sign-in, the queue
        assertThat(new SecurityConfig().reviewers(new ReviewerRepository(jdbc)).loadUserByUsername("T_Dev").getAuthorities())
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_QA");
        assertThat(desk.queue(null, 500, DEV)).extracting(QueueRow::rowId).contains(p1, p2);

        // decisions and undo, recorded by the trigger though the role cannot write review_event
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        desk.decide(d("penalty", p1, "approve"), OFF);
        desk.undo(d("penalty", p1, "approve"), OFF);
        desk.decide(new Decision("penalty", p2, "reject", "буруу"), DEV);
        desk.undo(d("penalty", p2, "reject"), DEV);

        assertThat(desk.progress()).isNotEmpty();
        assertThat(shown(desk.provisionHistory("penalty", p1))).containsExactly(
                "undo_approve Name t_off #" + p1 + " 100 нэгж · individual",
                "approve Name t_off #" + p1 + " 100 нэгж · individual",
                "qa_pass Name t_dev #" + p1 + " 100 нэгж · individual");
        assertThat(desk.history(null, false, null, 2, DEV)).extracting(HistoryEvent::event)
                .containsExactly("undo_reject", "reject");
    }

    @Test
    void theRoleCannotChangeClaimsTheHistoryTheAccountsOrTheSchema() {
        Map<String, String> refused = new LinkedHashMap<>();
        // the claims: amounts, law text, the unit rate, rows themselves
        refused.put("UPDATE penalty SET unit_count = 1 WHERE id = " + p1, "permission denied for table penalty");
        refused.put("UPDATE deadline SET duration_value = 1", "permission denied for table deadline");
        refused.put("DELETE FROM penalty WHERE id = " + p1, "permission denied for table penalty");
        refused.put("INSERT INTO penalty (chunk_id, law_id, article, part, subject, unit_count, raw_excerpt) "
                + "VALUES ('t_role:0.1', 't_role', '0.1', '9', 'individual', 1, 'x')", "permission denied for table penalty");
        refused.put("UPDATE chunk SET text = 'x' WHERE chunk_id = 't_role:0.1'", "permission denied for table chunk");
        refused.put("UPDATE config SET value = '1'", "permission denied for table config");
        // the history: neither forged nor erased, nor its guard removed
        refused.put("INSERT INTO review_event (kind, row_id, event, source, actor, claim, decision) "
                + "VALUES ('penalty', 1, 'approve', 'desk', 't_off', '{}', '{}')", "permission denied for table review_event");
        refused.put("UPDATE review_event SET actor = 'x'", "permission denied for table review_event");
        refused.put("DELETE FROM review_event", "permission denied for table review_event");
        refused.put("TRUNCATE review_event", "permission denied for table review_event");
        refused.put("ALTER TABLE review_event DISABLE TRIGGER review_event_no_change", "must be owner");
        refused.put("DROP TRIGGER penalty_review_event ON penalty", "must be owner");
        refused.put("CREATE OR REPLACE FUNCTION log_review_event() RETURNS trigger LANGUAGE plpgsql "
                + "AS $$ BEGIN RETURN NEW; END $$", "permission denied for schema public");  // checked before ownership
        // the desk's accounts, and becoming the owner
        refused.put("INSERT INTO reviewer (username, display_name, role, password_hash) "
                + "VALUES ('t_x', 'x', 'official', '$2a$10$x')", "permission denied for table reviewer");
        refused.put("UPDATE reviewer SET role = 'official' WHERE username = 't_dev'", "permission denied for table reviewer");
        refused.put("SET ROLE traffic", "permission denied to set role");
        // the schema
        refused.put("CREATE TABLE t_role_x (i int)", "permission denied for schema public");

        Map<String, String> got = new LinkedHashMap<>();
        refused.keySet().forEach(sql -> got.put(sql, refusal(sql)));
        refused.forEach((sql, why) -> assertThat(got.get(sql)).as(sql).contains(why));
    }

    @Test
    void theRoleCannotPassItsOwnChangeOffAsAReload() {
        // any role can set this; only the loader (who can delete rows) is believed
        jdbc.sql("SELECT set_config('review.source', 'embed_load', true)").query().singleValue();
        jdbc.sql("UPDATE penalty SET qa_by = 't_dev', qa_at = now(), verified_by = 't_off', verified_at = now() "
                + "WHERE id = :id").param("id", p1).update();

        List<String> events = jdbc.sql("SELECT event || ' ' || source || ' ' || actor FROM review_event "
                        + "WHERE kind = 'penalty' AND row_id = :id ORDER BY id")
                .param("id", p1).query(String.class).list();
        assertThat(events).containsExactly("qa_pass db traffic_app", "approve db traffic_app");
    }
}
