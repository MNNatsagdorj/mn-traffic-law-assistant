package mn.police.assistant.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import mn.police.assistant.admin.AccountController.AccountChange;
import mn.police.assistant.admin.AccountController.NewAccount;
import mn.police.assistant.admin.AccountController.PasswordReset;
import mn.police.assistant.admin.AccountRepository.Account;
import mn.police.assistant.admin.AccountRepository.AccountEvent;
import mn.police.assistant.auth.Passwords;
import mn.police.assistant.auth.SecondFactorRepository;
import mn.police.assistant.auth.SecondFactorRepository.Factor;
import mn.police.assistant.auth.Totp;
import mn.police.assistant.chat.AnswerContract;
import mn.police.assistant.chat.AnswerContract.Citation;
import mn.police.assistant.chat.AnswerContract.Confidence;
import mn.police.assistant.pii.PiiKeys;
import mn.police.assistant.qalog.QaLogController;
import mn.police.assistant.qalog.QaLogRepository;
import mn.police.assistant.qalog.QaLogRepository.QuestionRow;
import mn.police.assistant.qalog.QaLogController.RevealRequest;
import mn.police.assistant.qalog.QaLogController.Revealed;
import mn.police.assistant.qalog.QaLogWriter;
import mn.police.assistant.web.ApiException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The super-admin's side of the admin site against a real schema (008, 009):
 * the account changes and their record, the second sign-in factor, and the
 * question log, written encrypted and read only with a recorded reason. Fixture accounts go in as the owner;
 * everything after runs as the backend's role, traffic_app, in one
 * transaction that is rolled back.
 *
 *   IT_DB_URL=jdbc:postgresql://127.0.0.1:5432/traffic mvn test -Dtest=AdminDbTest
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
class AdminDbTest {

    static final String KEY = Base64.getEncoder().encodeToString("admin-db-test key, 32 bytes long".getBytes());
    static final String QUESTION = "УБА-1234 дугаартай машинаар согтуу жолоодоод баригдлаа. Торгууль хэд вэ?";

    final DriverManagerDataSource ds =
            new DriverManagerDataSource(System.getenv("IT_DB_URL"), "traffic", "traffic");
    final DataSourceTransactionManager txm = new DataSourceTransactionManager(ds);
    final JdbcClient jdbc = JdbcClient.create(ds);   // joins the test's transaction
    final ObjectMapper json = new ObjectMapper();
    final Passwords passwords = new Passwords(new BCryptPasswordEncoder(4));
    final AccountRepository accounts = new AccountRepository(jdbc);
    final SecondFactorRepository factors = new SecondFactorRepository(jdbc);
    final AccountController admin = new AccountController(accounts, passwords, factors);
    final PiiKeys keys = new PiiKeys(KEY, "t_k1", "");
    final QaLogRepository qaLog = new QaLogRepository(jdbc);
    final QaLogWriter writer = new QaLogWriter(qaLog, keys, json, "test-model");
    final QaLogController log = new QaLogController(qaLog, keys, json);
    TransactionStatus tx;

    static final Authentication SA = auth("t_sa", "SUPERADMIN");
    static final Authentication DEV = auth("t_dev", "QA");

    static Authentication auth(String user, String role) {
        return UsernamePasswordAuthenticationToken.authenticated(user, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    @BeforeEach
    void fixturesThenActAsTheBackend() {
        tx = txm.getTransaction(new DefaultTransactionDefinition());
        for (String[] r : new String[][]{{"t_sa", "superadmin"}, {"t_sa2", "superadmin"},
                {"t_dev", "qa"}, {"t_off", "official"}}) {
            jdbc.sql("INSERT INTO reviewer (username, display_name, role, password_hash) VALUES (:u, :n, :r, '$2a$04$x')")
                    .param("u", r[0]).param("n", "Name " + r[0]).param("r", r[1]).update();
        }
        jdbc.sql("SET LOCAL SESSION AUTHORIZATION traffic_app").update();
    }

    @AfterEach
    void rollback() {
        txm.rollback(tx);
    }

    /** Runs {@code action} in a savepoint: a refusal does not end the test's transaction. */
    <T> T inSavepoint(Supplier<T> action) {
        Object sp = tx.createSavepoint();
        try {
            T t = action.get();
            tx.releaseSavepoint(sp);
            return t;
        } catch (RuntimeException e) {
            tx.rollbackToSavepoint(sp);
            throw e;
        }
    }

    HttpStatus statusOf(Runnable action) {
        try {
            inSavepoint(() -> { action.run(); return null; });
            return HttpStatus.OK;
        } catch (ApiException e) {
            return e.status();
        }
    }

    String passwordHash(String username) {
        return jdbc.sql("SELECT password_hash FROM reviewer WHERE username = :u").param("u", username)
                .query(String.class).single();
    }

    @Test
    void theSuperAdminManagesDeskAccountsAndEveryChangeIsRecorded() {
        Account created = admin.create(new NewAccount(" T_New ", "Шинэ Хүн", "qa", "long enough password"), SA).getBody();
        assertThat(created).isNotNull();
        assertThat(created.username()).isEqualTo("t_new");
        assertThat(created.role()).isEqualTo("qa");
        assertThat(passwords.matches("long enough password", passwordHash("t_new"))).isTrue();

        assertThat(admin.change("t_new", new AccountChange("Шинэ Нэр", "official"), SA))
                .extracting(Account::displayName, Account::role).containsExactly("Шинэ Нэр", "official");
        admin.resetPassword("t_new", new PasswordReset("another long password"), SA);
        assertThat(passwords.matches("another long password", passwordHash("t_new"))).isTrue();
        assertThat(admin.disable("t_new", SA).disabledAt()).isNotNull();
        assertThat(admin.enable("t_new", SA).disabledAt()).isNull();

        List<AccountEvent> events = admin.events("t_new", null, 50);
        assertThat(events).extracting(AccountEvent::event).containsExactly(
                "enabled", "disabled", "password_changed", "role_changed", "renamed", "created");
        assertThat(events).allSatisfy(e -> {
            assertThat(e.actor()).isEqualTo("t_sa");
            assertThat(e.actorName()).isEqualTo("Name t_sa");
            assertThat(e.source()).isEqualTo("admin");
        });
        assertThat(events.get(3).detail()).isEqualTo(Map.of("from", "qa", "to", "official"));
        assertThat(events.get(4).detail()).isEqualTo(Map.of("from", "Шинэ Хүн", "to", "Шинэ Нэр"));
        // the fixtures went in as the owner: recorded as made in the database
        assertThat(admin.events("t_dev", null, 50)).extracting(e -> e.event() + " " + e.source() + " " + e.actor())
                .containsExactly("created db traffic");
        assertThat(accounts.list()).extracting(Account::username).contains("t_sa", "t_dev", "t_new");
    }

    @Test
    void whatTheAdminSiteRefuses() {
        assertThat(statusOf(() -> admin.create(new NewAccount("t_dev", "x", "qa", "long enough password"), SA)))
                .as("taken").isEqualTo(HttpStatus.CONFLICT);
        assertThat(statusOf(() -> admin.create(new NewAccount("Бат", "x", "qa", "long enough password"), SA)))
                .as("not latin").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> admin.create(new NewAccount("t_x", "x", "superadmin", "long enough password"), SA)))
                .as("a super-admin").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> admin.create(new NewAccount("t_x", "x", "qa", "short"), SA)))
                .as("short password").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> admin.create(new NewAccount("t_x", " ", "qa", "long enough password"), SA)))
                .as("no name").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> admin.change("t_sa", new AccountChange("x", null), SA)))
                .as("one's own").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(statusOf(() -> admin.disable("t_sa2", SA)))
                .as("another super-admin").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(statusOf(() -> admin.change("t_dev", new AccountChange(null, "superadmin"), SA)))
                .as("made a super-admin").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> admin.disable("t_nobody", SA))).isEqualTo(HttpStatus.NOT_FOUND);
        // Of this test's accounts only: a database that has been used has real
        // accounts whose changes from the site are rightly recorded as "admin".
        assertThat(admin.events(null, null, 200)).filteredOn(e -> e.username().startsWith("t_"))
                .extracting(AccountEvent::source).doesNotContain("admin");
    }

    @Test
    void theDatabaseHoldsTheRulesEvenIfTheBackendSkippedThem() {
        String hash = passwords.hash("long enough password");
        // one's own password: yes
        assertThat(accounts.setPassword("t_dev", "t_dev", hash)).isTrue();
        // anything else, unless a super-admin
        assertThat(dbRefusal(() -> accounts.setPassword("t_dev", "t_off", hash))).contains("may not change other accounts");
        assertThat(dbRefusal(() -> accounts.change("t_sa", "t_sa", "x", null))).contains("only its own password");
        assertThat(dbRefusal(() -> accounts.change("t_sa", "t_dev", null, "superadmin"))).contains("made by the owner");
        assertThat(dbRefusal(() -> accounts.setDisabled("t_sa", "t_sa2", true))).contains("changed by the owner");
        assertThat(dbRefusal(() -> accounts.create("t_sa", "t_x", "x", "superadmin", hash))).contains("made by the owner");
        assertThat(dbRefusal(() -> accounts.create("t_ghost", "t_x", "x", "qa", hash))).contains("not an active account");
        // a super-admin's own password: yes
        assertThat(accounts.setPassword("t_sa", "t_sa", hash)).isTrue();
    }

    @Test
    void aSecondFactorIsSetUpOnceUsedOnceAndResetOnlyByASuperAdmin() {
        String secret = Totp.newSecret();
        // Set up with the step of the code that proved it: that code is used up.
        OffsetDateTime since = factors.enroll("t_dev", secret, 100);
        assertThat(factors.find("t_dev")).get().extracting(Factor::secret, Factor::lastStep)
                .containsExactly(secret, 100L);
        assertThat(dbRefusal(() -> factors.enroll("t_dev", Totp.newSecret(), 200))).contains("already has a second factor");
        assertThat(factors.find("t_dev").orElseThrow().secret()).isEqualTo(secret);

        // One code, one sign-in; an older one is no good either.
        assertThat(factors.use("t_dev", 100)).isFalse();
        assertThat(factors.use("t_dev", 101)).isTrue();
        assertThat(factors.use("t_dev", 101)).isFalse();
        assertThat(factors.use("t_dev", 99)).isFalse();
        assertThat(factors.use("t_nobody", 500)).isFalse();

        // The account list says since when; the sign-in reads the same date.
        assertThat(accounts.find("t_dev").orElseThrow().secondFactorSince()).isEqualTo(since);
        assertThat(accounts.find("t_off").orElseThrow().secondFactorSince()).isNull();

        // Reset: by an active super-admin, of an account that is not one.
        assertThat(dbRefusal(() -> factors.reset("t_off", "t_dev"))).contains("not an active super-admin");
        factors.enroll("t_sa2", Totp.newSecret(), 1);
        assertThat(dbRefusal(() -> factors.reset("t_sa", "t_sa2"))).contains("reset by the owner in psql");
        assertThat(statusOf(() -> admin.resetSecondFactor("t_sa", SA))).as("one's own").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(admin.resetSecondFactor("t_dev", SA).secondFactorSince()).isNull();
        assertThat(factors.find("t_dev")).isEmpty();
        assertThat(factors.reset("t_sa", "t_dev")).as("nothing left to reset").isFalse();

        // Recorded under who did it.
        assertThat(admin.events("t_dev", null, 50)).extracting(e -> e.event() + " " + e.source() + " " + e.actor())
                .containsExactly("second_factor_reset admin t_sa", "second_factor_set admin t_dev", "created db traffic");

        // Only through the functions: the backend's role reads and moves last_step, nothing else.
        assertThat(dbRefusal(() -> jdbc.sql("INSERT INTO staff_totp (username, secret) VALUES ('t_off', :s)")
                .param("s", Totp.newSecret()).update())).contains("permission denied");
        assertThat(dbRefusal(() -> jdbc.sql("UPDATE staff_totp SET secret = :s WHERE username = 't_sa2'")
                .param("s", Totp.newSecret()).update())).contains("permission denied");
        assertThat(dbRefusal(() -> jdbc.sql("DELETE FROM staff_totp WHERE username = 't_sa2'").update()))
                .contains("permission denied");
        assertThat(dbRefusal(() -> factors.enroll("t_ghost", Totp.newSecret(), 1))).contains("not an active account");
        assertThat(dbRefusal(() -> factors.enroll("t_off", "not a secret", 1))).contains("staff_totp_secret_check");
    }

    String dbRefusal(Runnable action) {
        try {
            inSavepoint(() -> { action.run(); return null; });
            return "(not refused)";
        } catch (DataAccessException e) {
            return NestedExceptionUtils.getMostSpecificCause(e).getMessage();
        }
    }

    static AnswerContract answer() {
        return new AnswerContract("Та согтуугаар жолоодсон байна.", List.of("Зогсоо."), List.of(), null, List.of(),
                List.of(new Citation("zorchil:14.7", "zorchil", "14.7", null, "…", "Согтуу жолоодох")),
                Confidence.MEDIUM, "Цагдаад хандана уу.", "disclaimer");
    }

    long newest() {
        return log.list(null, false, 1).getFirst().id();
    }

    @Test
    void questionsAreStoredEncryptedAndReadOnlyWithARecordedReason() {
        writer.record(QUESTION, answer(), Set.of("zorchil:14.7", "zorchil:3.4"), null, 1234, "203.0.113.7");
        QuestionRow row = log.list(null, false, 1).getFirst();
        assertThat(row.model()).isEqualTo("test-model");
        assertThat(row.refused()).isFalse();
        assertThat(row.refusalReason()).isNull();
        assertThat(row.retrievedIds()).containsExactly("zorchil:14.7", "zorchil:3.4");
        assertThat(row.citedIds()).containsExactly("zorchil:14.7");
        assertThat(row.grounded()).isTrue();
        assertThat(row.confidence()).isEqualTo("MEDIUM");
        assertThat(row.latencyMs()).isEqualTo(1234);
        assertThat(row.keyId()).isEqualTo("t_k1");
        assertThat(row.reads()).isZero();

        // the backend's role cannot read what is encrypted, nor the client hash
        assertThat(dbRefusal(() -> jdbc.sql("SELECT question_enc FROM qa_log").query().listOfRows()))
                .contains("permission denied for table qa_log");
        assertThat(dbRefusal(() -> jdbc.sql("SELECT client_hash FROM qa_log").query().listOfRows()))
                .contains("permission denied for table qa_log");

        // no reason, or not a super-admin: nothing shown, nothing recorded
        assertThat(statusOf(() -> log.reveal(row.id(), new RevealRequest("   short  "), SA))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(statusOf(() -> log.reveal(row.id(), new RevealRequest("checking a complaint"), DEV)))
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(statusOf(() -> log.reveal(Long.MAX_VALUE, new RevealRequest("checking a complaint"), SA)))
                .isEqualTo(HttpStatus.NOT_FOUND);
        long accessBefore = log.access(null, 200).stream().filter(a -> a.qaLogId() == row.id()).count();
        assertThat(accessBefore).isZero();

        Revealed r = log.reveal(row.id(), new RevealRequest("  Иргэний гомдлыг шалгаж байна  "), SA);
        assertThat(r.question()).isEqualTo(QUESTION);
        assertThat(r.answer().situationSummary()).isEqualTo("Та согтуугаар жолоодсон байна.");
        assertThat(r.answer().citations()).extracting(Citation::chunkId).containsExactly("zorchil:14.7");

        var access = log.access(null, 1).getFirst();
        assertThat(access.id()).isEqualTo(r.accessId());
        assertThat(access.actor()).isEqualTo("t_sa");
        assertThat(access.actorName()).isEqualTo("Name t_sa");
        assertThat(access.qaLogId()).isEqualTo(row.id());
        assertThat(access.reason()).isEqualTo("Иргэний гомдлыг шалгаж байна");
        assertThat(log.list(null, false, 1).getFirst().reads()).isEqualTo(1);

        // the record of readings is append-only, for the backend as for anyone
        assertThat(dbRefusal(() -> jdbc.sql("DELETE FROM pii_access").update()))
                .contains("permission denied for table pii_access");
        // the retention job runs as the backend; a new question is kept
        qaLog.purge();
        assertThat(newest()).isEqualTo(row.id());
    }

    @Test
    void whyAnAnswerWasRefusedIsKeptInTheClearAndListed() {
        // Read back as the backend's role (010_refusal_reason.sql grants it the column).
        writer.record(QUESTION, answer(), Set.of("zorchil:14.7"),
                "citation to a chunk no tool returned: zorchil:14.8", 900, null);
        QuestionRow refused = log.list(null, false, 1).getFirst();
        assertThat(refused.refused()).isTrue();
        assertThat(refused.refusalReason()).isEqualTo("citation to a chunk no tool returned: zorchil:14.8");
        assertThat(jdbc.sql("SELECT refusal_reason FROM qa_log WHERE id = :id").param("id", refused.id())
                .query(String.class).single()).startsWith("citation to a chunk");

        // A reason longer than any the validator writes is cut, not refused by the database.
        writer.record(QUESTION, answer(), Set.of(), "x".repeat(1000), 900, null);
        assertThat(log.list(null, false, 1).getFirst().refusalReason()).hasSize(300);
    }

    @Test
    void aRowWhoseKeyIsNotConfiguredIsNotOpenedAndNotRecordedAsRead() {
        PiiKeys other = new PiiKeys(Base64.getEncoder().encodeToString(new byte[32]), "t_k9", "");
        new QaLogWriter(qaLog, other, json, "test-model").record(QUESTION, answer(), Set.of(), null, 5, null);
        long id = newest();
        assertThat(statusOf(() -> log.reveal(id, new RevealRequest("checking a complaint"), SA)))
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(log.access(null, 200)).noneMatch(a -> a.qaLogId() == id);
    }

    @Test
    void withoutAKeyNothingIsLogged() {
        long before = jdbc.sql("SELECT count(*) FROM qa_log").query(Long.class).single();
        new QaLogWriter(qaLog, new PiiKeys("", "k1", ""), json, "m").record(QUESTION, answer(), Set.of(), null, 5, null);
        assertThat(jdbc.sql("SELECT count(*) FROM qa_log").query(Long.class).single()).isEqualTo(before);
    }
}
