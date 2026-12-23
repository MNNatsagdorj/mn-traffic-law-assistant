package mn.police.assistant.review;

import mn.police.assistant.auth.AuthController;
import mn.police.assistant.auth.ReviewerRepository;
import mn.police.assistant.auth.SecurityConfig;
import mn.police.assistant.review.ReviewController.Decision;
import mn.police.assistant.review.ReviewRepository.HistoryEvent;
import mn.police.assistant.review.ReviewController.ReviewException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The review state machine and its history against a real schema
 * (init.sql + 002–006). Each test runs in one transaction that is rolled
 * back, fixtures and review_event rows included, so it runs on an empty or a
 * loaded DB and leaves no trace in the (append-only) history:
 *
 *   IT_DB_URL=jdbc:postgresql://127.0.0.1:55432/traffic mvn test -Dtest=ReviewDbTest
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
class ReviewDbTest {

    static final String LAW = "t_review";
    final DriverManagerDataSource ds =
            new DriverManagerDataSource(System.getenv("IT_DB_URL"), "traffic", "traffic");
    final DataSourceTransactionManager txm = new DataSourceTransactionManager(ds);
    final JdbcClient jdbc = JdbcClient.create(ds);   // joins the test's transaction
    final ReviewController desk = new ReviewController(new ReviewRepository(jdbc));
    TransactionStatus tx;

    static final Authentication DEV = auth("t_dev", "QA");
    static final Authentication DEV2 = auth("t_dev2", "QA");
    static final Authentication OFF = auth("t_off", "OFFICIAL");
    static final Authentication OFF2 = auth("t_off2", "OFFICIAL");

    long p1, p2, d1;

    static Authentication auth(String user, String role) {
        return UsernamePasswordAuthenticationToken.authenticated(user, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    @BeforeEach
    void fixtures() {
        tx = txm.getTransaction(new DefaultTransactionDefinition());
        jdbc.sql("INSERT INTO law (id, name_mn, source_url) VALUES (:l, 'Туршилтын хууль', 'https://legalinfo.mn/t')")
                .param("l", LAW).update();
        // article 0.1 sorts ahead of every real article, so the fixture rows
        // are inside the first page of the queue even on a loaded DB
        jdbc.sql("""
                INSERT INTO chunk (chunk_id, law_id, article, heading_path, text)
                VALUES ('t_review:0.1', :l, '0.1', '0.1 дүгээр зүйл. Туршилт',
                        '1.Туршилтын зөрчил гаргасан бол хүнийг зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.')
                """).param("l", LAW).update();
        p1 = penalty("1");
        p2 = penalty("2");
        d1 = jdbc.sql("""
                INSERT INTO deadline (chunk_id, law_id, article, part, kind, duration_value, duration_unit, raw_excerpt)
                VALUES ('t_review:0.1', :l, '0.1', '3', 'appeal', 5, 'day', 'ажлын 5 өдөр') RETURNING id
                """).param("l", LAW).query(Long.class).single();
        for (String[] r : new String[][]{{"t_dev", "qa"}, {"t_dev2", "qa"}, {"t_off", "official"}, {"t_off2", "official"}}) {
            jdbc.sql("INSERT INTO reviewer (username, display_name, role, password_hash) VALUES (:u, :n, :r, '$2a$10$x')")
                    .param("u", r[0]).param("n", "Name " + r[0]).param("r", r[1]).update();
        }
    }

    long penalty(String part) {
        return jdbc.sql("""
                INSERT INTO penalty (chunk_id, law_id, article, part, subject, unit_count, raw_excerpt)
                VALUES ('t_review:0.1', :l, '0.1', :p, 'individual', 100, 'зуун нэгжтэй') RETURNING id
                """).param("l", LAW).param("p", part).query(Long.class).single();
    }

    @AfterEach
    void rollback() {
        txm.rollback(tx);
    }

    List<Long> queue(Authentication who) {
        return desk.queue(null, 500, who).stream()
                .filter(r -> LAW.equals(r.lawId()))
                .map(ReviewRepository.QueueRow::rowId)
                .toList();
    }

    Map<String, Object> penaltyRow(long id) {
        return jdbc.sql("SELECT qa_by, qa_at, verified_by, verified_at, rejected_by, reject_reason FROM penalty WHERE id = :id")
                .param("id", id).query().singleRow();
    }

    static Decision d(String kind, long id, String action) { return new Decision(kind, id, action, null); }

    static HttpStatus statusOf(Throwable t) { return ((ReviewException) t).status; }

    @Test
    void qaQueueDropsRowsOnceQad_legalQueueShowsOnlyThose() {
        assertThat(queue(DEV)).contains(p1, p2, d1);
        assertThat(queue(OFF)).doesNotContain(p1, p2, d1);

        desk.decide(d("penalty", p1, "qa_pass"), DEV);

        assertThat(queue(DEV)).doesNotContain(p1).contains(p2, d1);
        assertThat(queue(OFF)).containsExactly(p1);
        assertThat(penaltyRow(p1).get("qa_by")).isEqualTo("t_dev");
    }

    @Test
    void undoingAnApprovalKeepsTheQa() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        desk.decide(d("penalty", p1, "approve"), OFF);
        assertThat(penaltyRow(p1).get("verified_by")).isEqualTo("t_off");
        assertThat(queue(OFF)).doesNotContain(p1);

        desk.undo(d("penalty", p1, "approve"), OFF);

        Map<String, Object> row = penaltyRow(p1);
        assertThat(row.get("verified_at")).isNull();
        assertThat(row.get("qa_by")).isEqualTo("t_dev");
        assertThat(row.get("qa_at")).isNotNull();
        assertThat(queue(OFF)).containsExactly(p1);
    }

    @Test
    void stagesAndRolesAreEnforced() {
        // sign-off before QA
        assertThatThrownBy(() -> desk.decide(d("penalty", p1, "approve"), OFF))
                .isInstanceOf(ReviewException.class).satisfies(t -> assertThat(statusOf(t)).isEqualTo(HttpStatus.CONFLICT));
        // wrong role for the action
        assertThatThrownBy(() -> desk.decide(d("penalty", p1, "approve"), DEV)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> desk.decide(d("penalty", p1, "qa_pass"), OFF)).isInstanceOf(AccessDeniedException.class);
        // a second QA pass, a second approval: 409, not a silent overwrite
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        assertThatThrownBy(() -> desk.decide(d("penalty", p1, "qa_pass"), DEV2))
                .isInstanceOf(ReviewException.class).hasMessage(ReviewController.STALE);
        assertThat(penaltyRow(p1).get("qa_by")).isEqualTo("t_dev");
        desk.decide(d("penalty", p1, "approve"), OFF);
        assertThatThrownBy(() -> desk.decide(d("penalty", p1, "approve"), OFF2)).isInstanceOf(ReviewException.class);
        assertThat(penaltyRow(p1).get("verified_by")).isEqualTo("t_off");
        // the official's reject cannot reach a row that skipped QA
        assertThatThrownBy(() -> desk.decide(d("penalty", p2, "reject"), OFF)).isInstanceOf(ReviewException.class);
        // a missing row is 404
        assertThatThrownBy(() -> desk.decide(d("penalty", -1, "reject"), DEV))
                .isInstanceOf(ReviewException.class).satisfies(t -> assertThat(statusOf(t)).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void noOneSignsOffTheirOwnQa() {
        // one person holding both accounts' names is outside what roles can
        // see; the row-level check catches a qa_by equal to the approver
        jdbc.sql("UPDATE penalty SET qa_by = 't_off', qa_at = now() WHERE id = :id").param("id", p1).update();
        assertThatThrownBy(() -> desk.decide(d("penalty", p1, "approve"), OFF))
                .isInstanceOf(ReviewException.class).hasMessage(ReviewController.OWN_QA);
        assertThat(penaltyRow(p1).get("verified_at")).isNull();
    }

    @Test
    void undoIsForYourOwnDecisionWhileTheNextStageHasNotActed() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        assertThatThrownBy(() -> desk.undo(d("penalty", p1, "qa_pass"), DEV2))
                .isInstanceOf(ReviewException.class).hasMessage(ReviewController.CANNOT_UNDO);

        desk.decide(d("penalty", p1, "approve"), OFF);
        assertThatThrownBy(() -> desk.undo(d("penalty", p1, "qa_pass"), DEV))
                .isInstanceOf(ReviewException.class);
        assertThat(penaltyRow(p1).get("qa_by")).isEqualTo("t_dev");
        assertThatThrownBy(() -> desk.undo(d("penalty", p1, "approve"), OFF2)).isInstanceOf(ReviewException.class);
        assertThat(penaltyRow(p1).get("verified_by")).isEqualTo("t_off");
    }

    @Test
    void rejectAndUndoAtEachStage() {
        desk.decide(new Decision("deadline", d1, "reject", "  хугацаа буруу  "), DEV);
        assertThat(queue(DEV)).doesNotContain(d1);
        assertThat(jdbc.sql("SELECT reject_reason FROM deadline WHERE id = :id").param("id", d1)
                .query(String.class).single()).isEqualTo("хугацаа буруу");
        desk.undo(d("deadline", d1, "reject"), DEV);
        assertThat(queue(DEV)).contains(d1);

        desk.decide(d("penalty", p2, "qa_pass"), DEV);
        desk.decide(d("penalty", p2, "reject"), OFF);
        assertThat(queue(OFF)).doesNotContain(p2);
        desk.undo(d("penalty", p2, "reject"), OFF);
        assertThat(queue(OFF)).contains(p2);
        assertThat(penaltyRow(p2).get("qa_by")).isEqualTo("t_dev");
    }

    @Test
    void signInLoadsTheAccountItsRoleAndName() {
        // what /api/auth/login authenticates against, and what /api/auth/me then reports
        var account = new SecurityConfig().reviewers(new ReviewerRepository(jdbc)).loadUserByUsername("  T_Off ");
        assertThat(account.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_OFFICIAL");
        var signedIn = UsernamePasswordAuthenticationToken.authenticated(account, null, account.getAuthorities());
        AuthController.Me me = new AuthController(null, null, null, null, null, null, null, null, null)
                .me(signedIn, new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", "tok"));
        assertThat(me).isEqualTo(new AuthController.Me(true, "t_off", "Name t_off", "official", "legal",
                "X-CSRF-TOKEN", "tok"));

        jdbc.sql("UPDATE reviewer SET disabled_at = now() WHERE username = 't_off'").update();
        assertThatThrownBy(() -> new SecurityConfig().reviewers(new ReviewerRepository(jdbc)).loadUserByUsername("t_off"))
                .isInstanceOf(org.springframework.security.core.userdetails.UsernameNotFoundException.class);
    }

    // ------------------------------------------------------------ history

    /** Events for one row: "event source actor". */
    List<String> history(String kind, long id) {
        return jdbc.sql("SELECT event || ' ' || source || ' ' || actor FROM review_event "
                        + "WHERE kind = :k AND row_id = :id ORDER BY id")
                .param("k", kind).param("id", id).query(String.class).list();
    }

    @Test
    void everyDecisionAndUndoIsKeptWithTheAccount() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        desk.decide(d("penalty", p1, "approve"), OFF);
        desk.undo(d("penalty", p1, "approve"), OFF);
        desk.decide(new Decision("penalty", p1, "reject", "хуучин заалт"), OFF);

        assertThat(history("penalty", p1)).containsExactly(
                "qa_pass desk t_dev", "approve desk t_off", "undo_approve desk t_off", "reject desk t_off");
        Map<String, Object> rejected = jdbc.sql("""
                SELECT reason, claim->>'unit_count' AS units, (claim->'qa_by') IS NOT NULL AS leaks,
                       decision->>'qa_by' AS qa_by, source_text IS NOT NULL AS has_text
                FROM review_event WHERE kind = 'penalty' AND row_id = :id AND event = 'reject'
                """).param("id", p1).query().singleRow();
        assertThat(rejected).containsEntry("reason", "хуучин заалт").containsEntry("units", "100")
                .containsEntry("leaks", false).containsEntry("qa_by", "t_dev").containsEntry("has_text", true);
        // the actor column is consumed by the trigger, never stored
        assertThat(jdbc.sql("SELECT review_actor FROM penalty WHERE id = :id").param("id", p1)
                .query(String.class).optional()).isEmpty();
        // the view reads by provision
        assertThat(jdbc.sql("SELECT actor_name || ' · ' || value FROM review_history "
                        + "WHERE law_id = :l AND part = '1' AND event = 'approve'")
                .param("l", LAW).query(String.class).single()).isEqualTo("Name t_off · 100 нэгж · individual");
    }

    @Test
    void aRefusedDecisionLeavesNoEvent() {
        assertThatThrownBy(() -> desk.decide(d("penalty", p1, "approve"), OFF)).isInstanceOf(ReviewException.class);
        assertThat(history("penalty", p1)).isEmpty();
    }

    @Test
    void changesThatBypassTheDeskAreRecordedAsDb() {
        String login = jdbc.sql("SELECT session_user").query(String.class).single();
        jdbc.sql("UPDATE deadline SET verified_by = 'someone', verified_at = now() WHERE id = :id")
                .param("id", d1).update();
        assertThat(history("deadline", d1)).containsExactly("approve db " + login);

        // a changed amount on a row someone already decided on
        desk.decide(d("penalty", p2, "qa_pass"), DEV);
        jdbc.sql("UPDATE penalty SET unit_count = 200 WHERE id = :id").param("id", p2).update();
        assertThat(history("penalty", p2)).containsExactly("qa_pass desk t_dev", "claim_edited db " + login);
        // an undecided row's claim may change freely (the loader re-parses)
        jdbc.sql("UPDATE penalty SET unit_count = 300 WHERE id = :id").param("id", p1).update();
        assertThat(history("penalty", p1)).isEmpty();
    }

    @Test
    void aReloadShowsAsRemovedAndCarriedOver() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        desk.decide(d("penalty", p1, "approve"), OFF);
        desk.decide(d("penalty", p2, "qa_pass"), DEV);

        // what embed_load.py does for one chunk, in its own transaction
        jdbc.sql("SELECT set_config('review.source', 'embed_load', true)").query().singleValue();
        jdbc.sql("DELETE FROM penalty WHERE chunk_id = 't_review:0.1'").update();
        long p1new = penalty("1");
        penalty("2");   // re-parsed differently: its QA is not carried over
        jdbc.sql("UPDATE penalty SET qa_by = 't_dev', qa_at = now(), verified_by = 't_off', verified_at = now() "
                + "WHERE id = :id").param("id", p1new).update();
        jdbc.sql("SELECT set_config('review.source', '', true)").query().singleValue();

        assertThat(history("penalty", p1)).endsWith("removed load embed_load");
        assertThat(history("penalty", p2)).endsWith("removed load embed_load");
        assertThat(history("penalty", p1new)).containsExactly("carried_over load embed_load");
        // the deadline had no decision: deleting it is not an event
        jdbc.sql("DELETE FROM deadline WHERE id = :id").param("id", d1).update();
        assertThat(history("deadline", d1)).isEmpty();
    }

    // ------------------------------------------------------- history on the desk

    /** What the desk shows for one entry: "event actorName #row value [lost] [text_changed]". */
    static List<String> shown(List<HistoryEvent> events) {
        return events.stream().map(e -> e.event() + " " + e.actorName() + " #" + e.rowId() + " " + e.value()
                + (e.lost() ? " lost" : "")
                + (e.textChanged() ? " text_changed" : "")).toList();
    }

    void asLoader(Runnable load) {
        jdbc.sql("SELECT set_config('review.source', 'embed_load', true)").query().singleValue();
        load.run();
        jdbc.sql("SELECT set_config('review.source', '', true)").query().singleValue();
    }

    @Test
    void theDeskShowsAProvisionsHistoryAcrossAReload() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        desk.decide(d("penalty", p1, "approve"), OFF);
        desk.undo(d("penalty", p1, "approve"), OFF);
        desk.decide(d("penalty", p2, "qa_pass"), DEV);     // part 2: another provision
        desk.decide(d("deadline", d1, "reject"), DEV);    // another kind

        // a reload that re-reads part 1 as 200 units: the QA does not carry over
        long[] p1new = new long[1];
        asLoader(() -> {
            jdbc.sql("DELETE FROM penalty WHERE id = :id").param("id", p1).update();
            p1new[0] = jdbc.sql("""
                    INSERT INTO penalty (chunk_id, law_id, article, part, subject, unit_count, raw_excerpt)
                    VALUES ('t_review:0.1', :l, '0.1', '1', 'individual', 200, 'хоёр зуун нэгжтэй') RETURNING id
                    """).param("l", LAW).query(Long.class).single();
        });

        // the new row is back in the QA queue; the reviewer sees what became of the old one
        assertThat(shown(desk.provisionHistory("penalty", p1new[0]))).containsExactly(
                "removed embed_load #" + p1 + " 100 нэгж · individual lost",
                "undo_approve Name t_off #" + p1 + " 100 нэгж · individual",
                "approve Name t_off #" + p1 + " 100 нэгж · individual",
                "qa_pass Name t_dev #" + p1 + " 100 нэгж · individual");
        assertThat(desk.provisionHistory("penalty", p2)).hasSize(1);
        assertThatThrownBy(() -> desk.provisionHistory("penalty", -1))
                .isInstanceOf(ReviewException.class).satisfies(t -> assertThat(statusOf(t)).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> desk.provisionHistory("penalty; x", p2)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aCarriedOverDecisionIsNotLost_andAnAmendedTextIsFlagged() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        long[] p1new = new long[1];
        asLoader(() -> {
            // what embed_load.py does, in its order: the amended text first, then
            // snapshot, delete, insert, copy the decision back
            jdbc.sql("UPDATE chunk SET text = text || ' (2026 оны нэмэлт)' WHERE chunk_id = 't_review:0.1'").update();
            Map<String, Object> saved = jdbc.sql("SELECT qa_by, qa_at FROM penalty WHERE id = :id")
                    .param("id", p1).query().singleRow();
            jdbc.sql("DELETE FROM penalty WHERE id = :id").param("id", p1).update();
            p1new[0] = penalty("1");
            jdbc.sql("UPDATE penalty SET qa_by = :by, qa_at = :at WHERE id = :id")
                    .param("by", saved.get("qa_by")).param("at", saved.get("qa_at")).param("id", p1new[0]).update();
        });

        // only the QA saw the old text; the reload's own entries saw the new one
        assertThat(shown(desk.provisionHistory("penalty", p1new[0]))).containsExactly(
                "carried_over embed_load #" + p1new[0] + " 100 нэгж · individual",
                "removed embed_load #" + p1 + " 100 нэгж · individual",
                "qa_pass Name t_dev #" + p1 + " 100 нэгж · individual text_changed");
    }

    @Test
    void recentHistoryIsNewestFirst_pagesBack_andFilters() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        desk.decide(d("penalty", p2, "qa_pass"), DEV2);
        desk.decide(d("penalty", p1, "approve"), OFF);
        desk.decide(d("deadline", d1, "reject"), DEV);

        List<HistoryEvent> page1 = desk.history(null, false, null, 3, DEV);
        assertThat(shown(page1)).containsExactly(
                "reject Name t_dev #" + d1 + " 5 day · appeal",
                "approve Name t_off #" + p1 + " 100 нэгж · individual",
                "qa_pass Name t_dev2 #" + p2 + " 100 нэгж · individual");
        assertThat(page1.get(1)).extracting(HistoryEvent::lawName, HistoryEvent::article, HistoryEvent::part,
                        HistoryEvent::headingPath, HistoryEvent::source, HistoryEvent::actor)
                .containsExactly("Туршилтын хууль", "0.1", "1", "0.1 дүгээр зүйл. Туршилт", "desk", "t_off");
        assertThat(page1.get(1).at()).isNotNull();
        long last = page1.get(2).id();
        assertThat(shown(desk.history(null, false, last, 1, DEV)))
                .containsExactly("qa_pass Name t_dev #" + p1 + " 100 нэгж · individual");

        assertThat(desk.history(null, true, null, 50, DEV)).extracting(HistoryEvent::event)
                .containsExactly("reject", "qa_pass");
        assertThat(desk.history("penalty", true, null, 50, DEV)).extracting(HistoryEvent::event)
                .containsExactly("qa_pass");
        assertThatThrownBy(() -> desk.history("x", false, null, 50, DEV)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theHistoryCannotBeRewritten() {
        desk.decide(d("penalty", p1, "qa_pass"), DEV);
        Object sp = tx.createSavepoint();
        assertThatThrownBy(() -> jdbc.sql("UPDATE review_event SET actor = 'x'").update())
                .hasMessageContaining("append-only");
        tx.rollbackToSavepoint(sp);
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM review_event").update())
                .hasMessageContaining("append-only");
        tx.rollbackToSavepoint(sp);
        assertThatThrownBy(() -> jdbc.sql("UPDATE penalty SET review_actor = 'nobody', qa_by = 'nobody', "
                        + "qa_at = now() WHERE id = :id").param("id", p2).update())
                .hasMessageContaining("not an active reviewer");
    }
}
