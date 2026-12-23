package mn.police.assistant.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import mn.police.assistant.admin.AccountController;
import mn.police.assistant.admin.AccountRepository;
import mn.police.assistant.chat.ChatController;
import mn.police.assistant.chat.ChatService;
import mn.police.assistant.law.LawBookController;
import mn.police.assistant.law.LawBooks;
import mn.police.assistant.law.LawController;
import mn.police.assistant.law.LawRepository;
import mn.police.assistant.pii.PiiKeys;
import mn.police.assistant.qalog.QaLogController;
import mn.police.assistant.qalog.QaLogRepository;
import mn.police.assistant.review.ReviewController;
import mn.police.assistant.review.ReviewRepository;
import mn.police.assistant.web.MemoryRateCounter;
import mn.police.assistant.web.RateLimitFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The admin site's session sign-in, and who may call what: the review desk is
 * locked by account and role, the super-admin's pages by the super-admin
 * role, the citizen chat is open, anything else is shut. Requests carry the
 * session and the CSRF token the way the site does: the token comes from
 * /api/auth/me, never from a test helper, except where a test is about the
 * role check rather than the token.
 */
@WebMvcTest(controllers = {AuthController.class, ReviewController.class, ChatController.class,
        AccountController.class, QaLogController.class, LawController.class, LawBookController.class})
@Import({SecurityConfig.class, MemoryRateCounter.class, LoginThrottle.class, Passwords.class})
class SecurityTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired MemoryRateCounter counter;
    @MockitoBean ReviewRepository reviews;
    @MockitoBean ChatService chat;
    @MockitoBean UserDetailsService reviewers;
    @MockitoBean AccountRepository accounts;
    @MockitoBean QaLogRepository qaLog;
    @MockitoBean PiiKeys keys;
    @MockitoBean LawRepository laws;
    @MockitoBean LawBooks books;

    static final String PASSWORD = "correct horse battery staple";
    static final String APPROVE = "{\"kind\":\"penalty\",\"rowId\":1,\"action\":\"approve\"}";
    static final String QUESTION = "{\"text\":\"Торгууль хэд вэ?\"}";

    /** What the database holds for t_dev now; a test changes them to change the account. */
    volatile String devHash;
    volatile String devRole;

    @BeforeEach
    void accounts() {
        counter.clear();
        String hash = new BCryptPasswordEncoder().encode(PASSWORD);
        devHash = hash;
        devRole = "qa";
        doThrow(new UsernameNotFoundException("no active reviewer")).when(reviewers).loadUserByUsername(anyString());
        // A new object per call, as from the database: sign-in erases the password of the one it gets.
        doAnswer(inv -> new StaffUser("t_dev", devHash, devRole, "Dev Name")).when(reviewers).loadUserByUsername("t_dev");
        doAnswer(inv -> new StaffUser("t_sa", hash, "superadmin", "SA Name")).when(reviewers).loadUserByUsername("t_sa");
    }

    /** Header name and token, as the site reads them. */
    record Csrf(String header, String token) {}

    JsonNode me(MockHttpSession session) throws Exception {
        String body = mvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    Csrf csrfOf(JsonNode me) {
        return new Csrf(me.get("csrfHeader").asText(), me.get("csrfToken").asText());
    }

    MockHttpServletRequestBuilder postJson(String path, String body, MockHttpSession session, Csrf c) {
        var request = post(path).session(session).contentType(MediaType.APPLICATION_JSON).content(body);
        return c == null ? request : request.header(c.header(), c.token());
    }

    static String login(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    static String passwordChange(String current, String next) {
        return "{\"current\":\"" + current + "\",\"next\":\"" + next + "\"}";
    }

    MockHttpSession signIn(String username) throws Exception {
        var session = new MockHttpSession();
        mvc.perform(postJson("/api/auth/login", login(username, PASSWORD), session, csrfOf(me(session))))
                .andExpect(status().isNoContent());
        return session;
    }

    @Test
    void signInThenOutTheWayTheSiteDoes() throws Exception {
        var session = new MockHttpSession();
        JsonNode anonymous = me(session);
        assertThat(anonymous.get("authenticated").asBoolean()).isFalse();
        assertThat(anonymous.get("username").isNull()).isTrue();
        Csrf before = csrfOf(anonymous);
        assertThat(before.header()).isEqualTo("X-CSRF-TOKEN");
        assertThat(before.token()).isNotBlank();
        String anonymousId = session.getId();

        // Name case and spaces are ignored, as they are at /api/auth/login.
        mvc.perform(postJson("/api/auth/login", login("  T_Dev ", PASSWORD), session, before))
                .andExpect(status().isNoContent());
        assertThat(session.getId()).as("a new session id at sign-in").isNotEqualTo(anonymousId);

        // The token from before sign-in no longer works.
        mvc.perform(postJson("/api/review/decide", APPROVE, session, before))
                .andExpect(status().isForbidden());

        JsonNode signedIn = me(session);
        assertThat(signedIn.get("authenticated").asBoolean()).isTrue();
        assertThat(signedIn.get("username").asText()).isEqualTo("t_dev");
        assertThat(signedIn.get("displayName").asText()).isEqualTo("Dev Name");
        assertThat(signedIn.get("role").asText()).isEqualTo("qa");
        assertThat(signedIn.get("stage").asText()).isEqualTo("qa");
        Csrf after = csrfOf(signedIn);

        // Signed in with a good token: the role check is what refuses a QA sign-off.
        mvc.perform(postJson("/api/review/decide", APPROVE, session, after))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(ReviewController.FORBIDDEN));

        mvc.perform(postJson("/api/auth/logout", "", session, after)).andExpect(status().isNoContent());
        assertThat(session.isInvalid()).isTrue();
        mvc.perform(get("/api/review/queue").session(session)).andExpect(status().isUnauthorized());
        verifyNoInteractions(reviews);
    }

    @Test
    void signInNeedsTheCsrfToken() throws Exception {
        var session = new MockHttpSession();
        me(session);
        mvc.perform(postJson("/api/auth/login", login("t_dev", PASSWORD), session, null))
                .andExpect(status().isForbidden());
        assertThat(me(session).get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void aWrongPasswordAndAnUnknownNameGetTheSameAnswer() throws Exception {
        for (String body : new String[]{login("t_dev", "wrong"), login("nobody", PASSWORD),
                "{\"username\":\"t_dev\"}", "{}"}) {
            var session = new MockHttpSession();
            Csrf c = csrfOf(me(session));
            mvc.perform(postJson("/api/auth/login", body, session, c))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value(AuthController.BAD_CREDENTIALS));
            assertThat(me(session).get("authenticated").asBoolean()).isFalse();
        }
    }

    @Test
    void fiveWrongPasswordsBlockTheNameEvenWithTheRightOne() throws Exception {
        var session = new MockHttpSession();
        Csrf c = csrfOf(me(session));
        for (int i = 0; i < 5; i++) {
            mvc.perform(postJson("/api/auth/login", login("t_dev", "wrong " + i), session, c))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(postJson("/api/auth/login", login("t_dev", PASSWORD), session, c))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "900"))
                .andExpect(jsonPath("$.message").value(LoginThrottle.TOO_MANY));
        assertThat(me(session).get("authenticated").asBoolean()).isFalse();
        // another account from the same address is not blocked by t_dev's failures
        signIn("t_sa");
    }

    @Test
    void basicAuthIsNotAcceptedAndNoBrowserDialogIsAskedFor() throws Exception {
        mvc.perform(get("/api/review/queue").with(httpBasic("t_dev", PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("WWW-Authenticate"));
        verifyNoInteractions(reviews);
    }

    @Test
    void anonymousCannotReachTheDeskOrTheAdminPages() throws Exception {
        for (String path : new String[]{"/api/review/queue", "/api/review/progress", "/api/review/history",
                "/api/review/history/provision?kind=penalty&rowId=1", "/api/admin/accounts",
                "/api/admin/accounts/events", "/api/admin/questions", "/api/admin/questions/access"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/review/decide").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(APPROVE))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/password").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(passwordChange(PASSWORD, "a brand new password")))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(reviews, accounts, qaLog);
    }

    @Test
    void pathsOutsideTheApiAreShut() throws Exception {
        // the old static desk, actuator-style paths, the api docs (off outside profile local)
        for (String path : new String[]{"/review.html", "/", "/actuator/health", "/api/other"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    @WithMockUser(username = "dev", roles = "QA")
    void signedInStaffStillCannotReachOtherPaths() throws Exception {
        mvc.perform(get("/review.html")).andExpect(status().isForbidden());
    }

    @Test
    void citizenChatNeedsNoLoginAndNoCsrfToken() throws Exception {
        // Any status the controller itself produces proves the request got past security.
        when(chat.answer(anyString(), any(), any())).thenThrow(new ResponseStatusException(HttpStatus.I_AM_A_TEAPOT));
        mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
                .andExpect(status().isIAmATeapot());
    }

    @Test
    void theLawListIsOpenToReadAndShutToEverythingElse() throws Exception {
        when(laws.list()).thenReturn(List.of(new LawRepository.Law("zorchil", "Зөрчлийн тухай",
                "https://legalinfo.mn/mn/detail?lawId=12695", OffsetDateTime.parse("2026-12-22T08:16:31Z"))));
        mvc.perform(get("/api/laws"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=600, public"))
                .andExpect(jsonPath("$[0].id").value("zorchil"))
                .andExpect(jsonPath("$[0].nameMn").value("Зөрчлийн тухай"))
                .andExpect(jsonPath("$[0].sourceUrl").value("https://legalinfo.mn/mn/detail?lawId=12695"))
                .andExpect(jsonPath("$[0].fetchedAt").exists());
        // Only that one read: no writing, and nothing underneath it.
        mvc.perform(post("/api/laws").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/laws/zorchil")).andExpect(status().isUnauthorized());
    }

    @Test
    void theRulesAndTheFinesAreOpenToReadAndShutToEverythingElse() throws Exception {
        when(books.rules()).thenReturn(new LawBooks.RuleBook("durem", List.of(new LawBooks.Chapter(
                "Арван хоёр. Тээврийн хэрэгслийн хурд", List.of(new LawBooks.Clause("12.1", "12.1. ..."))))));
        when(books.fines()).thenReturn(new LawBooks.FineBook(1000, true, List.of(new LawBooks.FineArticle(
                "zorchil", "14.7", "14.7 дугаар зүйл. ...", List.of(new LawBooks.FinePart("1", "1. ...", List.of(
                        new LawBooks.Sanction("1", "individual", 20, 20000, false, null, null, null, null,
                                false, true))))))));
        mvc.perform(get("/api/rules"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=600, public"))
                .andExpect(jsonPath("$.chapters[0].clauses[0].article").value("12.1"));
        // A rejected amount must not stay in browsers for long.
        mvc.perform(get("/api/fines"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.gated").value(true))
                .andExpect(jsonPath("$.articles[0].parts[0].sanctions[0].mnt").value(20000));
        for (String path : List.of("/api/rules", "/api/fines")) {
            mvc.perform(post(path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(get(path + "/1")).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void questionsPerAddressAreLimited() throws Exception {
        for (int i = 0; i < 20; i++) {
            mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
                    .andExpect(status().isOk());
        }
        mvc.perform(post("/api/chat/stream").contentType(MediaType.APPLICATION_JSON).content(QUESTION))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "60"))
                .andExpect(jsonPath("$.message").value(RateLimitFilter.TOO_MANY_QUESTIONS));
        // another address is counted apart
        mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON).content(QUESTION)
                        .with(r -> { r.setRemoteAddr("10.0.0.2"); return r; }))
                .andExpect(status().isOk());
        verify(chat, org.mockito.Mockito.times(21)).answer(anyString(), any(), any());
    }

    @Test
    @WithMockUser(username = "bat", roles = "OFFICIAL")
    void officialCannotQa() throws Exception {
        mvc.perform(post("/api/review/decide").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"penalty\",\"rowId\":1,\"action\":\"qa_pass\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(ReviewController.FORBIDDEN));
        verifyNoInteractions(reviews);
    }

    @Test
    @WithMockUser(username = "bat", roles = "OFFICIAL")
    void aDecisionWithoutTheCsrfTokenIsRefused() throws Exception {
        mvc.perform(post("/api/review/decide").contentType(MediaType.APPLICATION_JSON).content(APPROVE))
                .andExpect(status().isForbidden());
        verifyNoInteractions(reviews);
    }

    @Test
    @WithMockUser(username = "bat", roles = "OFFICIAL")
    void unknownKindOrActionIs400() throws Exception {
        mvc.perform(post("/api/review/decide").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"penalty; DROP TABLE x\",\"rowId\":1,\"action\":\"approve\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/review/undo").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"penalty\",\"rowId\":1}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(reviews);
    }

    @Test
    void aSuperAdminManagesAccountsAndReadsTheLogButDoesNotReview() throws Exception {
        var session = signIn("t_sa");
        JsonNode me = me(session);
        assertThat(me.get("role").asText()).isEqualTo("superadmin");
        assertThat(me.get("stage").isNull()).as("no review stage").isTrue();

        for (String path : new String[]{"/api/admin/accounts", "/api/admin/accounts/events",
                "/api/admin/questions", "/api/admin/questions/access"}) {
            mvc.perform(get(path).session(session)).andExpect(status().isOk());
        }
        mvc.perform(get("/api/review/queue").session(session)).andExpect(status().isForbidden());
        mvc.perform(postJson("/api/review/decide", APPROVE, session, csrfOf(me))).andExpect(status().isForbidden());
        verifyNoInteractions(reviews);
    }

    @Test
    void reviewersCannotReachTheAdminPages() throws Exception {
        var session = signIn("t_dev");
        for (String path : new String[]{"/api/admin/accounts", "/api/admin/accounts/events",
                "/api/admin/questions", "/api/admin/questions/access"}) {
            mvc.perform(get(path).session(session)).andExpect(status().isForbidden());
        }
        Csrf c = csrfOf(me(session));
        mvc.perform(postJson("/api/admin/questions/1/reveal", "{\"reason\":\"just looking around\"}", session, c))
                .andExpect(status().isForbidden());
        mvc.perform(postJson("/api/admin/accounts",
                        "{\"username\":\"x1\",\"displayName\":\"x\",\"role\":\"official\",\"password\":\"long enough pw\"}",
                        session, c))
                .andExpect(status().isForbidden());
        verifyNoInteractions(accounts, qaLog);
    }

    @Test
    void aSessionEndsWhenItsAccountChanges() throws Exception {
        // a new role
        var session = signIn("t_dev");
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isOk());
        devRole = "official";
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isUnauthorized());
        assertThat(session.isInvalid()).isTrue();

        // a password reset by a super-admin
        session = signIn("t_dev");
        devHash = new BCryptPasswordEncoder().encode("reset by the super-admin");
        assertThat(me(session).get("authenticated").asBoolean()).isFalse();

        // disabled
        devHash = new BCryptPasswordEncoder().encode(PASSWORD);
        session = signIn("t_dev");
        doThrow(new UsernameNotFoundException("no active reviewer")).when(reviewers).loadUserByUsername("t_dev");
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void staffChangeTheirOwnPasswordAndStaySignedIn() throws Exception {
        var session = signIn("t_dev");
        Csrf c = csrfOf(me(session));
        doAnswer(inv -> {
            devHash = inv.getArgument(2);
            return true;
        }).when(accounts).setPassword(eq("t_dev"), eq("t_dev"), anyString());

        mvc.perform(postJson("/api/auth/password", passwordChange("wrong", "a brand new password"), session, c))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(AuthController.WRONG_CURRENT));
        mvc.perform(postJson("/api/auth/password", passwordChange(PASSWORD, "short"), session, c))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(Passwords.TOO_SHORT));
        mvc.perform(postJson("/api/auth/password", passwordChange(PASSWORD, PASSWORD), session, c))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(AuthController.SAME_PASSWORD));
        mvc.perform(postJson("/api/auth/password", passwordChange(PASSWORD, "a brand new password"), session, null))
                .andExpect(status().isForbidden());
        verify(accounts, never()).setPassword(any(), any(), any());

        mvc.perform(postJson("/api/auth/password", passwordChange(PASSWORD, "a brand new password"), session, c))
                .andExpect(status().isNoContent());
        assertThat(new BCryptPasswordEncoder().matches("a brand new password", devHash)).isTrue();
        // this session goes on; one signed in before the change would not
        assertThat(me(session).get("authenticated").asBoolean()).isTrue();
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isOk());
    }
}
