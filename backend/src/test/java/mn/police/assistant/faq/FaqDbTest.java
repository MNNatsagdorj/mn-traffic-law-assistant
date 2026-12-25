package mn.police.assistant.faq;

import mn.police.assistant.chat.AnswerContract;
import mn.police.assistant.chat.AnswerContract.Confidence;
import mn.police.assistant.faq.FaqController.Approval;
import mn.police.assistant.faq.FaqController.Draft;
import mn.police.assistant.faq.FaqController.Edit;
import mn.police.assistant.faq.FaqController.FaqView;
import mn.police.assistant.faq.FaqRepository.FaqEvent;
import mn.police.assistant.retrieval.ChunkRepository;
import mn.police.assistant.retrieval.EmbeddingClient;
import mn.police.assistant.retrieval.HybridRetriever;
import mn.police.assistant.retrieval.LatinMongolian;
import mn.police.assistant.tools.LawTools;
import mn.police.assistant.web.ApiException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.web.client.RestClient;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The reviewed answers (011_faq.sql) against a real schema, as the backend's
 * database role: the desk's rules, the same rules held by the table's trigger
 * whatever the backend sends, and what the chat serves.
 *
 * <p>Fixtures go in as the owner; then the test acts as traffic_app with
 * SET LOCAL SESSION AUTHORIZATION, which needs a superuser login (the compose
 * db's traffic is one). Each test is one transaction, rolled back. The
 * embedding server is a table of vectors chosen for each test.
 */
@EnabledIfEnvironmentVariable(named = "IT_DB_URL", matches = ".+")
class FaqDbTest {

    static final String LAW = "t_faq";
    static final String P1 = "t_faq:0.1", P2 = "t_faq:0.2";
    static final String Q = "Б ангиллын үнэмлэхээр ямар машин жолоодож болох вэ?";
    static final String A = "Б ангиллын үнэмлэхээр суудлын автомашин жолоодно.";

    final DriverManagerDataSource ds = new DriverManagerDataSource(System.getenv("IT_DB_URL"),
            System.getenv().getOrDefault("IT_DB_USER", "traffic"),
            System.getenv().getOrDefault("IT_DB_PASSWORD", "traffic"));
    final DataSourceTransactionManager txm = new DataSourceTransactionManager(ds);
    final JdbcClient jdbc = JdbcClient.create(ds);   // joins the test's transaction
    TransactionStatus tx;

    /** What the embedding server returns for a text, as searched; e1 for any other. */
    final Map<String, String> vectors = new HashMap<>();
    final EmbeddingClient embeddings = new EmbeddingClient(RestClient.builder(), "http://127.0.0.1:9", 1024) {
        @Override
        public String embedQuery(String text) { return vectors.getOrDefault(text, toward(1, 1.0)); }
    };
    final FaqRepository faqs = new FaqRepository(jdbc);
    final ChunkRepository chunks = new ChunkRepository(jdbc);
    final FaqService service = new FaqService(faqs, chunks, embeddings, new LatinMongolian(chunks),
            new LawTools(null, null, false, false), 0.93, 0.75);
    final FaqController desk = new FaqController(faqs, service, chunks, new HybridRetriever(chunks, embeddings));

    static final Authentication QA = auth("t_fqa", "QA");
    static final Authentication OFF = auth("t_foff", "OFFICIAL");
    static final Authentication OFF2 = auth("t_foff2", "OFFICIAL");

    static Authentication auth(String user, String role) {
        return UsernamePasswordAuthenticationToken.authenticated(user, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    @BeforeEach
    void fixturesThenActAsTheBackend() {
        tx = txm.getTransaction(new DefaultTransactionDefinition());
        jdbc.sql("INSERT INTO law (id, name_mn, source_url) VALUES (:l, 'Туршилтын дүрэм', 'https://legalinfo.mn/t')")
                .param("l", LAW).update();
        jdbc.sql("""
                INSERT INTO chunk (chunk_id, law_id, article, heading_path, text) VALUES
                ('t_faq:0.1', :l, '0.1', '0.1 дүгээр зүйл. Ангилал',
                 '0.1 дүгээр зүйл. Ангилал\n1.“B” ангиллын үнэмлэхээр суудлын автомашин жолоодно.'),
                ('t_faq:0.2', :l, '0.2', '0.2 дугаар зүйл. Хугацаа',
                 '0.2 дугаар зүйл. Хугацаа\n1.Үнэмлэх арван жил хүчинтэй.')
                """).param("l", LAW).update();
        for (String[] r : new String[][]{{"t_fqa", "qa"}, {"t_foff", "official"}, {"t_foff2", "official"}}) {
            jdbc.sql("INSERT INTO reviewer (username, display_name, role, password_hash) VALUES (:u, :n, :r, '$2a$10$x')")
                    .param("u", r[0]).param("n", "Name " + r[0]).param("r", r[1]).update();
        }
        actAsTheBackend();
    }

    void actAsTheBackend() { jdbc.sql("SET LOCAL SESSION AUTHORIZATION traffic_app").update(); }

    void actAsTheOwner() { jdbc.sql("SET LOCAL SESSION AUTHORIZATION DEFAULT").update(); }

    @AfterEach
    void rollback() {
        txm.rollback(tx);
    }

    /**
     * A unit vector at cosine {@code cos} from basis vector e{@code axis},
     * the rest of it along e{@code axis + 1}.
     */
    static String toward(int axis, double cos) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 1024; i++) {
            if (i > 0) sb.append(',');
            sb.append(i == axis ? cos : i == axis + 1 ? Math.sqrt(1 - cos * cos) : 0.0);
        }
        return sb.append(']').toString();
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

    FaqView write(Authentication who, List<String> wordings) {
        return desk.write(new Draft(Q, wordings, A, List.of(P1)), who);
    }

    FaqView approve(FaqView v, Authentication who) {
        return desk.approve(v.faq().id(), new Approval(v.faq().writtenAt()), who);
    }

    static HttpStatus status(Runnable r) {
        try {
            r.run();
            return null;
        } catch (ApiException e) {
            return e.status();
        }
    }

    static List<String> shown(List<FaqEvent> events) {
        return events.stream().map(e -> e.event() + " " + e.actor() + " " + e.status()).toList();
    }

    @Test
    void aDraftIsServedOnlyOnceAnotherOfficialApprovesIt() {
        FaqView v = write(QA, List.of());
        assertThat(v.faq().status()).isEqualTo("draft");
        assertThat(v.faq().writtenBy()).isEqualTo("t_fqa");
        assertThat(v.faq().writtenByName()).isEqualTo("Name t_fqa");
        assertThat(v.faq().inForce()).isTrue();
        assertThat(v.faq().served()).isFalse();
        assertThat(v.provisions()).extracting(FaqController.Provision::citation)
                .containsExactly("0.1 дүгээр зүйл");
        assertThat(service.answer(Q)).as("a draft is not served").isEmpty();

        assertThat(status(() -> approve(v, QA))).isEqualTo(HttpStatus.FORBIDDEN);
        FaqView approved = approve(v, OFF);
        assertThat(approved.faq().status()).isEqualTo("approved");
        assertThat(approved.faq().approvedBy()).isEqualTo("t_foff");
        assertThat(approved.faq().served()).isTrue();

        FaqService.Served served = service.answer(Q).orElseThrow();
        AnswerContract a = served.answer();
        assertThat(served.faqId()).isEqualTo(v.faq().id());
        assertThat(a.situationSummary()).isEqualTo(A);
        assertThat(a.reviewed().faqId()).isEqualTo(v.faq().id());
        assertThat(a.reviewed().question()).isEqualTo(Q);
        assertThat(a.reviewed().approvedAt()).isEqualTo(approved.faq().approvedAt());
        assertThat(a.confidence()).isEqualTo(Confidence.HIGH);
        assertThat(a.isGrounded()).isTrue();
        assertThat(a.disclaimer()).isEqualTo(LawTools.DISCLAIMER_MN);
        assertThat(a.citations()).singleElement().satisfies(c -> {
            assertThat(c.chunkId()).isEqualTo(P1);
            assertThat(c.lawId()).isEqualTo(LAW);
            assertThat(c.article()).isEqualTo("0.1");
            // The law's own words, without the heading line, as under a model's answer.
            assertThat(c.quote()).isEqualTo("1.“B” ангиллын үнэмлэхээр суудлын автомашин жолоодно.");
        });

        assertThat(shown(desk.history(v.faq().id()))).containsExactly(
                "approved t_foff approved", "written t_fqa draft");
    }

    @Test
    void nobodyApprovesTheirOwnAnswerNorTextChangedSinceTheyReadIt() {
        FaqView v = write(OFF, List.of());
        assertThat(status(() -> approve(v, OFF))).as("own answer").isEqualTo(HttpStatus.CONFLICT);

        FaqView edited = desk.edit(v.faq().id(), new Edit(Q, List.of(), A + " Мотоцикл үгүй.", List.of(P1),
                v.faq().writtenAt()), QA);
        assertThat(edited.faq().writtenBy()).as("the last edit is what is approved").isEqualTo("t_fqa");
        assertThat(status(() -> approve(v, OFF2))).as("approves text not read").isEqualTo(HttpStatus.CONFLICT);
        assertThat(status(() -> desk.edit(v.faq().id(), new Edit(Q, List.of(), A, List.of(P1),
                v.faq().writtenAt()), OFF2))).as("edits over another edit").isEqualTo(HttpStatus.CONFLICT);

        // The writer of the first text approves the second, which someone else wrote.
        assertThat(approve(edited, OFF).faq().served()).isTrue();

        // An edit of an approved answer is a draft again: what is served is what was approved.
        FaqView reworded = desk.edit(v.faq().id(), new Edit(Q, List.of(), A, List.of(P1, P2),
                faqs.find(v.faq().id()).orElseThrow().writtenAt()), QA);
        assertThat(reworded.faq().status()).isEqualTo("draft");
        assertThat(reworded.faq().approvedBy()).isNull();
        assertThat(service.answer(Q)).isEmpty();
        assertThat(shown(desk.history(v.faq().id()))).containsExactly(
                "edited t_fqa draft", "approved t_foff approved", "edited t_fqa draft", "written t_foff draft");
    }

    @Test
    void theTableHoldsTheRulesWhateverTheBackendSends() {
        long id = faqs.insert(Q, List.of(), A, List.of(P1), List.of(toward(1, 1.0)), "t_foff");
        String where = " WHERE id = " + id;

        assertThat(refusal("UPDATE faq SET status = 'approved', changed_by = 't_foff'" + where))
                .contains("approved by someone other than who wrote it");
        assertThat(refusal("UPDATE faq SET status = 'approved', changed_by = 't_fqa'" + where))
                .contains("only an official approves");
        assertThat(refusal("UPDATE faq SET status = 'approved'" + where))
                .contains("must name the account");
        assertThat(refusal("UPDATE faq SET answer = 'Өөр хариулт.', changed_by = 'nobody'" + where))
                .contains("is not an active reviewer");
        assertThat(refusal("UPDATE faq SET status = 'retired', changed_by = 't_fqa'" + where))
                .contains("only an official retires");
        // Who, when and on what basis are the trigger's: the role cannot write them.
        assertThat(refusal("UPDATE faq SET approved_by = 't_foff2'" + where)).contains("permission denied");
        assertThat(refusal("UPDATE faq SET basis = 'x'" + where)).contains("permission denied");
        assertThat(refusal("DELETE FROM faq" + where)).contains("permission denied");
        assertThat(refusal("""
                INSERT INTO faq_event (faq_id, event, source, actor, question, wordings, answer, chunk_ids, status)
                VALUES (1, 'approved', 'desk', 'x', 'q', '{}', 'a', '{}', 'approved')""")).contains("permission denied");
        assertThat(refusal("UPDATE faq_event SET actor = 'x' WHERE faq_id = " + id)).contains("permission denied");

        // Not written by its writer: approved, then retired; nothing comes back from retired.
        jdbc.sql("UPDATE faq SET status = 'approved', changed_by = 't_foff2'" + where).update();
        jdbc.sql("UPDATE faq SET status = 'retired', changed_by = 't_foff'" + where).update();
        assertThat(refusal("UPDATE faq SET status = 'approved', changed_by = 't_foff2'" + where))
                .contains("does not go from retired to approved");
        // Recomputing the embeddings is no event, and keeps the approval's record.
        jdbc.sql("UPDATE faq SET embeddings = CAST(:v AS vector[]), changed_by = 't_fqa'" + where)
                .param("v", FaqRepository.vectorArray(List.of(toward(2, 1.0)))).update();
        assertThat(shown(faqs.events(id))).containsExactly(
                "retired t_foff retired", "approved t_foff2 approved", "written t_foff draft");
        assertThat(faqs.find(id).orElseThrow().approvedBy()).isEqualTo("t_foff2");
    }

    @Test
    void anAnswerStopsBeingServedWhenTheLawItRestsOnChanges() {
        FaqView v = approve(write(QA, List.of()), OFF);
        assertThat(service.answer(Q)).isPresent();

        // A corpus refresh rewrites an amended provision under the same id (embed_load.py).
        actAsTheOwner();
        jdbc.sql("UPDATE chunk SET text = text || ' Нэмэлт.' WHERE chunk_id = :id").param("id", P1).update();
        actAsTheBackend();
        FaqRepository.Faq stale = faqs.find(v.faq().id()).orElseThrow();
        assertThat(stale.status()).isEqualTo("approved");
        assertThat(stale.served()).as("approved on other words").isFalse();
        assertThat(service.answer(Q)).isEmpty();

        // The answer still holds: back to draft unedited, and approved again on today's text.
        FaqView reopened = desk.reopen(v.faq().id(), QA);
        assertThat(reopened.faq().status()).isEqualTo("draft");
        assertThat(approve(reopened, OFF2).faq().served()).isTrue();
        assertThat(service.answer(Q)).isPresent();

        // Repealed: not served, and not approved again.
        actAsTheOwner();
        jdbc.sql("UPDATE chunk SET in_force_to = current_date WHERE chunk_id = :id").param("id", P1).update();
        actAsTheBackend();
        assertThat(service.answer(Q)).isEmpty();
        FaqView repealed = desk.reopen(v.faq().id(), QA);
        assertThat(repealed.faq().inForce()).isFalse();
        assertThat(repealed.provisions()).singleElement().satisfies(p -> assertThat(p.inForce()).isFalse());
        assertThat(status(() -> approve(repealed, OFF))).isEqualTo(HttpStatus.CONFLICT);
        assertThat(shown(desk.history(v.faq().id()))).startsWith("reopened t_fqa draft", "approved t_foff2 approved",
                "reopened t_fqa draft");
    }

    @Test
    void aQuestionIsAnsweredOnlyWithItsOwnLicenceCategoryAndNearEnough() {
        String other = "Б ангиллын жолооч ямар машин барьж болох вэ?";
        vectors.put(Q, toward(1, 1.0));
        vectors.put(other, toward(3, 1.0));
        FaqView v = approve(write(QA, List.of(other, other, Q, " ")), OFF);
        assertThat(v.faq().wordings()).as("no blanks, repeats or the question again").containsExactly(other);

        // The same vector, another category: the embedding cannot tell them apart.
        String cLicence = "C ангиллын үнэмлэхээр ямар машин жолоодож болох вэ?";
        vectors.put(cLicence, toward(1, 1.0));
        assertThat(service.consult(cLicence)).as("neither served nor offered").isEmpty();
        FaqController.Near near = desk.match(cLicence).nearest().get(0);
        assertThat(near.similarity()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(near.codesAgree()).isFalse();
        assertThat(near.wouldServe()).isFalse();
        assertThat(near.wouldOffer()).isFalse();
        assertThat(service.taken(cLicence, v.faq().id())).as("nor taken").isEmpty();

        // B typed in Latin letters is the law's “B”, as Б is.
        String latinB = "B ангиллын үнэмлэхээр ямар машин жолоодож болох вэ?";
        vectors.put(latinB, toward(1, 1.0));
        assertThat(service.answer(latinB)).isPresent();

        // Near the other wording, not the question.
        String byWording = "Б ангиллын үнэмлэхтэй хүн юу барьж болох вэ?";
        vectors.put(byWording, toward(3, 0.95));
        assertThat(service.answer(byWording)).isPresent();
        near = desk.match(byWording).nearest().get(0);
        assertThat(near.wording()).isEqualTo(other);
        assertThat(near.similarity()).isCloseTo(0.95, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(near.wouldServe()).isTrue();
        assertThat(near.wouldOffer()).isFalse();

        // Near, not near enough to serve unasked: 0.911 is what another
        // question measured (README item 44). Its question is offered, and
        // the reader who takes it gets its answer.
        String nearMiss = "Б ангиллын үнэмлэх авахад юу хэрэгтэй вэ?";
        vectors.put(nearMiss, toward(1, 0.91));
        assertThat(service.answer(nearMiss)).isEmpty();
        assertThat(service.consult(nearMiss)).get().isInstanceOfSatisfying(FaqService.Offered.class, o -> {
            assertThat(o.faqId()).isEqualTo(v.faq().id());
            assertThat(o.question()).isEqualTo(Q);
            assertThat(o.similarity()).isCloseTo(0.91, org.assertj.core.data.Offset.offset(1e-6));
        });
        near = desk.match(nearMiss).nearest().get(0);
        assertThat(near.wouldServe()).isFalse();
        assertThat(near.wouldOffer()).isTrue();
        assertThat(desk.match(nearMiss).offerSimilarity()).isEqualTo(0.75);
        assertThat(service.taken(nearMiss, v.faq().id())).get()
                .satisfies(s -> assertThat(s.answer().reviewed().faqId()).isEqualTo(v.faq().id()));
        assertThat(service.taken(nearMiss, v.faq().id() + 1)).as("another answer").isEmpty();

        // Not near: nothing offered, and nothing to take.
        String far = "Б ангиллын үнэмлэхийн хугацаа дуусвал яах вэ?";
        vectors.put(far, toward(1, 0.7));
        assertThat(service.consult(far)).isEmpty();
        assertThat(desk.match(far).nearest().get(0).wouldOffer()).isFalse();
        assertThat(service.taken(far, v.faq().id())).isEmpty();
    }

    @Test
    void anOfficialRetiresAnAnswerAndAnEditBringsItBackAsADraft() {
        FaqView v = approve(write(QA, List.of()), OFF);
        assertThat(status(() -> desk.retire(v.faq().id(), QA))).isEqualTo(HttpStatus.FORBIDDEN);
        FaqView retired = desk.retire(v.faq().id(), OFF2);
        assertThat(retired.faq().status()).isEqualTo("retired");
        assertThat(retired.faq().retiredBy()).isEqualTo("t_foff2");
        assertThat(service.answer(Q)).isEmpty();
        assertThat(service.taken(Q, v.faq().id())).as("retired while offered: not taken either").isEmpty();
        assertThat(desk.match(Q).nearest()).as("the desk's test leaves retired answers out")
                .extracting(n -> n.faq().faq().id()).doesNotContain(v.faq().id());
        assertThat(status(() -> desk.retire(v.faq().id(), OFF2))).isEqualTo(HttpStatus.CONFLICT);
        assertThat(status(() -> desk.reopen(v.faq().id(), QA))).isEqualTo(HttpStatus.CONFLICT);

        FaqView back = desk.edit(v.faq().id(), new Edit(Q, List.of(), A + " Шинэчилсэн.", List.of(P1),
                retired.faq().writtenAt()), QA);
        assertThat(back.faq().status()).isEqualTo("draft");
        assertThat(back.faq().retiredBy()).isNull();
        assertThat(desk.list()).extracting(f -> f.faq().id()).contains(v.faq().id());
    }

    @Test
    void theDeskSaysWhatIsWrongWithWhatIsWritten() {
        assertThat(status(() -> desk.write(new Draft("Юу?", List.of(), A, List.of(P1)), QA)))
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> desk.write(new Draft(Q, List.of(), A, List.of()), QA)))
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(status(() -> desk.write(new Draft(Q, java.util.stream.IntStream.range(0, 11)
                .mapToObj(i -> "Өөр асуулт " + i).toList(), A, List.of(P1)), QA))).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> desk.write(new Draft(Q, List.of(), A, List.of(P1, "t_faq:9.9")), QA))
                .isInstanceOf(ApiException.class).hasMessageContaining("t_faq:9.9");
        assertThat(status(() -> desk.write(new Draft(Q, List.of(), A, List.of(P1)), auth("t_sa", "SUPERADMIN"))))
                .isEqualTo(HttpStatus.FORBIDDEN);

        FaqView v = write(QA, List.of());
        assertThatThrownBy(() -> desk.edit(v.faq().id(), new Edit(" " + Q, List.of(), A, List.of(P1),
                v.faq().writtenAt()), QA)).isInstanceOf(ApiException.class).hasMessage(FaqController.UNCHANGED);
        assertThat(status(() -> desk.history(-1))).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(desk.provisions(P2)).extracting(FaqController.Provision::chunkId).containsExactly(P2);
    }

    @Test
    void anEmbeddingServerThatDoesNotAnswerSendsTheQuestionToTheModel() {
        FaqService broken = new FaqService(faqs, chunks, new EmbeddingClient(RestClient.builder(), "http://127.0.0.1:9", 1024),
                new LatinMongolian(chunks), new LawTools(null, null, false, false), 0.93, 0.75);
        assertThat(broken.answer(Q)).isEqualTo(Optional.empty());
        assertThat(broken.consult(Q)).isEqualTo(Optional.empty());
        // An answer taken is asked for: "not now", not "not this one".
        assertThatThrownBy(() -> broken.taken(Q, 1)).isInstanceOf(RuntimeException.class);
    }
}
