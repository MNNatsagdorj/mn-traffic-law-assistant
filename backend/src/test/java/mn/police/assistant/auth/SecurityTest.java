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
import org.springframework.dao.DuplicateKeyException;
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

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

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
 * role check rather than the token. Every sign-in takes the password and then
 * a code from the account's authenticator app (009_second_factor.sql); the
 * factors live in a map standing in for staff_totp.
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
    @MockitoBean SecondFactorRepository factors;

    static final String PASSWORD = "correct horse battery staple";
    static final String APPROVE = "{\"kind\":\"penalty\",\"rowId\":1,\"action\":\"approve\"}";
    static final String QUESTION = "{\"text\":\"Торгууль хэд вэ?\"}";

    /** What the database holds for t_dev now; a test changes them to change the account. */
    volatile String devHash;
    volatile String devRole;

    /** staff_totp: each account's secret, when it was set up, the last step used. */
    final Map<String, SecondFactorRepository.Factor> stored = new ConcurrentHashMap<>();
    static final String DEV_SECRET = Totp.newSecret();
    static final String SA_SECRET = Totp.newSecret();
    static final OffsetDateTime SET_UP = OffsetDateTime.of(2026, 12, 23, 1, 0, 0, 0, ZoneOffset.UTC);

    Instant since(String username) {
        SecondFactorRepository.Factor f = stored.get(username);
        return f == null ? null : f.enabledAt().toInstant();
    }

    @BeforeEach
    void accounts() {
        counter.clear();
        String hash = new BCryptPasswordEncoder().encode(PASSWORD);
        devHash = hash;
        devRole = "qa";
        doThrow(new UsernameNotFoundException("no active reviewer")).when(reviewers).loadUserByUsername(anyString());
        // A new object per call, as from the database: sign-in erases the password of the one it gets.
        doAnswer(inv -> new StaffUser("t_dev", devHash, devRole, "Dev Name", since("t_dev")))
                .when(reviewers).loadUserByUsername("t_dev");
        doAnswer(inv -> new StaffUser("t_sa", hash, "superadmin", "SA Name", since("t_sa")))
                .when(reviewers).loadUserByUsername("t_sa");

        stored.clear();
        stored.put("t_dev", new SecondFactorRepository.Factor(DEV_SECRET, SET_UP, 0));
        stored.put("t_sa", new SecondFactorRepository.Factor(SA_SECRET, SET_UP, 0));
        doAnswer(inv -> Optional.ofNullable(stored.get((String) inv.getArgument(0))))
                .when(factors).find(anyString());
        doAnswer(inv -> {
            String u = inv.getArgument(0);
            long step = inv.getArgument(1);
            SecondFactorRepository.Factor f = stored.get(u);
            if (f == null || f.lastStep() >= step) return false;
            stored.put(u, new SecondFactorRepository.Factor(f.secret(), f.enabledAt(), step));
            return true;
        }).when(factors).use(anyString(), org.mockito.ArgumentMatchers.anyLong());
        doAnswer(inv -> {
            String u = inv.getArgument(0);
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            if (stored.putIfAbsent(u, new SecondFactorRepository.Factor(inv.getArgument(1), now,
                    inv.getArgument(2))) != null) {
                throw new DuplicateKeyException("already has a second factor");
            }
            return now;
        }).when(factors).enroll(anyString(), anyString(), org.mockito.ArgumentMatchers.anyLong());
        doAnswer(inv -> stored.remove((String) inv.getArgument(1)) != null)
                .when(factors).reset(anyString(), anyString());
    }

    static String secretOf(String username) {
        return username.equals("t_sa") ? SA_SECRET : DEV_SECRET;
    }

    /** The code the account's app shows now. */
    static String codeNow(String secret) {
        return Totp.code(secret, Totp.step(Instant.now()));
    }

    static String code(String code) {
        return "{\"code\":\"" + code + "\"}";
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

    /** Password, then the code; as if the last code was used half a minute ago, so this one is new. */
    MockHttpSession signIn(String username) throws Exception {
        var session = new MockHttpSession();
        mvc.perform(postJson("/api/auth/login", login(username, PASSWORD), session, csrfOf(me(session))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("code"));
        SecondFactorRepository.Factor f = stored.get(username);
        stored.put(username, new SecondFactorRepository.Factor(f.secret(), f.enabledAt(), 0));
        mvc.perform(postJson("/api/auth/second-factor", code(codeNow(f.secret())), session, csrfOf(me(session))))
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
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("code"))
                .andExpect(jsonPath("$.secret").doesNotExist());
        assertThat(session.getId()).as("a new session id after the password").isNotEqualTo(anonymousId);
        String halfwayId = session.getId();

        // The password alone signs nothing in.
        JsonNode halfway = me(session);
        assertThat(halfway.get("authenticated").asBoolean()).isFalse();
        mvc.perform(get("/api/review/queue").session(session)).andExpect(status().isUnauthorized());
        // The token from before the password no longer works.
        mvc.perform(postJson("/api/auth/second-factor", code(codeNow(DEV_SECRET)), session, before))
                .andExpect(status().isForbidden());

        mvc.perform(postJson("/api/auth/second-factor", code(codeNow(DEV_SECRET)), session, csrfOf(halfway)))
                .andExpect(status().isNoContent());
        assertThat(session.getId()).as("a new session id at sign-in").isNotEqualTo(halfwayId);

        // The token from before sign-in no longer works.
        mvc.perform(postJson("/api/review/decide", APPROVE, session, csrfOf(halfway)))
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

    // ---------------------------------------------------------------- second factor

    /** The password step, from an address; returns the session waiting for its code. */
    MockHttpSession password(String username, String address) throws Exception {
        var session = new MockHttpSession();
        mvc.perform(postJson("/api/auth/login", login(username, PASSWORD), session, csrfOf(me(session)))
                        .with(r -> { r.setRemoteAddr(address); return r; }))
                .andExpect(status().isOk());
        return session;
    }

    org.springframework.test.web.servlet.ResultActions sendCode(MockHttpSession session, String code, String address)
            throws Exception {
        return mvc.perform(postJson("/api/auth/second-factor", code(code), session, csrfOf(me(session)))
                .with(r -> { r.setRemoteAddr(address); return r; }));
    }

    /** A six-digit code that is not the one the app shows. */
    static String wrongCode(String secret) {
        String right = codeNow(secret);
        return right.equals("000000") ? "111111" : "000000";
    }

    @Test
    void aWrongCodeSignsNothingIn() throws Exception {
        var session = password("t_dev", "127.0.0.1");
        for (String c : new String[]{wrongCode(DEV_SECRET), "12345", "abcdef", ""}) {
            sendCode(session, c, "127.0.0.1")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value(AuthController.WRONG_CODE));
        }
        assertThat(me(session).get("authenticated").asBoolean()).isFalse();
        // The other account's code is no code for this one.
        String other = codeNow(SA_SECRET);
        if (!other.equals(codeNow(DEV_SECRET))) {
            sendCode(session, other, "127.0.0.1")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value(AuthController.WRONG_CODE));
        }
        assertThat(me(session).get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void noCodeIsCheckedWithoutThePasswordFirst() throws Exception {
        var session = new MockHttpSession();
        mvc.perform(postJson("/api/auth/second-factor", code(codeNow(DEV_SECRET)), session, csrfOf(me(session))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(AuthController.START_AGAIN));
        verify(factors, never()).use(anyString(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void thePasswordWaitsFiveMinutesForItsCode() throws Exception {
        var session = password("t_dev", "127.0.0.1");
        var pending = (AuthController.PendingSignIn) session.getAttribute(AuthController.PENDING);
        session.setAttribute(AuthController.PENDING, new AuthController.PendingSignIn(pending.username(),
                pending.passwordStamp(), null, Instant.now().minus(AuthController.PENDING_FOR).minusSeconds(1)));
        sendCode(session, codeNow(DEV_SECRET), "127.0.0.1")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(AuthController.START_AGAIN));
        // and it is gone: the next code finds nothing to finish
        sendCode(session, codeNow(DEV_SECRET), "127.0.0.1").andExpect(status().isConflict());
        assertThat(me(session).get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void aCodeSignsInOnce() throws Exception {
        String now = codeNow(DEV_SECRET);
        var first = password("t_dev", "127.0.0.1");
        sendCode(first, now, "127.0.0.1").andExpect(status().isNoContent());
        // The same code again, as someone who watched it typed would.
        var second = password("t_dev", "127.0.0.2");
        sendCode(second, now, "127.0.0.2")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(AuthController.WRONG_CODE));
        assertThat(me(second).get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void wrongCodesAreLimitedPerAccountFromEveryAddress() throws Exception {
        // four from each of two addresses and two from a third: ten for the account
        int sent = 0;
        for (String address : new String[]{"10.0.0.1", "10.0.0.2", "10.0.0.3"}) {
            var session = password("t_dev", address);
            for (int i = 0; i < 4 && sent < 10; i++, sent++) {
                sendCode(session, wrongCode(DEV_SECRET), address).andExpect(status().isUnauthorized());
            }
        }
        var session = password("t_dev", "10.0.0.4");
        sendCode(session, codeNow(DEV_SECRET), "10.0.0.4")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value(LoginThrottle.TOO_MANY));
        // another account is not blocked by them
        signIn("t_sa");
    }

    @Test
    void aRightPasswordDoesNotClearTheCountOfWrongCodes() throws Exception {
        for (int i = 0; i < 5; i++) {
            var session = password("t_dev", "127.0.0.1");
            sendCode(session, wrongCode(DEV_SECRET), "127.0.0.1").andExpect(status().isUnauthorized());
        }
        // five failures for the name from this address: now even the password is not checked
        var session = new MockHttpSession();
        mvc.perform(postJson("/api/auth/login", login("t_dev", PASSWORD), session, csrfOf(me(session))))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void aPasswordChangedBetweenTheTwoStepsMeansStartingAgain() throws Exception {
        var session = password("t_dev", "127.0.0.1");
        devHash = new BCryptPasswordEncoder().encode("reset by the super-admin");
        sendCode(session, codeNow(DEV_SECRET), "127.0.0.1")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(AuthController.START_AGAIN));
        assertThat(me(session).get("authenticated").asBoolean()).isFalse();
    }

    @Test
    void anAccountWithoutAFactorSetsOneUpWithItsFirstCode() throws Exception {
        stored.remove("t_dev");
        var session = new MockHttpSession();
        String body = mvc.perform(postJson("/api/auth/login", login("t_dev", PASSWORD), session, csrfOf(me(session))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("setup"))
                .andReturn().getResponse().getContentAsString();
        JsonNode step = json.readTree(body);
        String secret = step.get("secret").asText();
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(step.get("otpauthUri").asText())
                .startsWith("otpauth://totp/")
                .contains(":t_dev?secret=" + secret + "&issuer=")
                .endsWith("&algorithm=SHA1&digits=6&period=30");

        // A wrong code stores nothing.
        sendCode(session, wrongCode(secret), "127.0.0.1").andExpect(status().isUnauthorized());
        assertThat(stored).doesNotContainKey("t_dev");

        sendCode(session, codeNow(secret), "127.0.0.1").andExpect(status().isNoContent());
        assertThat(stored.get("t_dev").secret()).isEqualTo(secret);
        assertThat(me(session).get("authenticated").asBoolean()).isTrue();
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isOk());

        // From now on the password is followed by a code, and no new secret is shown.
        var again = new MockHttpSession();
        mvc.perform(postJson("/api/auth/login", login("t_dev", PASSWORD), again, csrfOf(me(again))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.next").value("code"))
                .andExpect(jsonPath("$.secret").doesNotExist());
    }

    @Test
    void aSessionEndsWhenItsSecondFactorIsResetOrSetUpAnew() throws Exception {
        var session = signIn("t_dev");
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isOk());
        stored.remove("t_dev");
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isUnauthorized());

        stored.put("t_dev", new SecondFactorRepository.Factor(DEV_SECRET, SET_UP, 0));
        session = signIn("t_dev");
        stored.put("t_dev", new SecondFactorRepository.Factor(DEV_SECRET, SET_UP.plusDays(1), 0));
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void aSessionSignedInWithoutASecondFactorIsNoLongerSignedIn() throws Exception {
        // As a session saved before 009: the same account, no factor date.
        var session = signIn("t_dev");
        var context = (org.springframework.security.core.context.SecurityContext) session.getAttribute(
                org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        StaffUser old = new StaffUser("t_dev", devHash, devRole, "Dev Name", null);
        context.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken
                .authenticated(old, null, old.getAuthorities()));
        mvc.perform(get("/api/review/progress").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void aSuperAdminResetsAnotherAccountsSecondFactorButNotTheirOwn() throws Exception {
        when(accounts.find("t_dev")).thenReturn(Optional.of(new AccountRepository.Account("t_dev", "Dev Name", "qa",
                SET_UP, null, null)));
        when(accounts.find("t_sa")).thenReturn(Optional.of(new AccountRepository.Account("t_sa", "SA Name",
                "superadmin", SET_UP, null, SET_UP)));
        var dev = signIn("t_dev");
        var session = signIn("t_sa");
        Csrf c = csrfOf(me(session));

        mvc.perform(postJson("/api/admin/accounts/t_dev/second-factor/reset", "", session, null))
                .andExpect(status().isForbidden());
        mvc.perform(postJson("/api/admin/accounts/t_dev/second-factor/reset", "", session, c))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("t_dev"));
        verify(factors).reset("t_sa", "t_dev");
        // t_dev's session is over; t_dev sets a new factor up at the next sign-in.
        mvc.perform(get("/api/review/progress").session(dev)).andExpect(status().isUnauthorized());

        mvc.perform(postJson("/api/admin/accounts/t_sa/second-factor/reset", "", session, c))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(
                        "Өөрийн бүртгэлийг энд өөрчлөхгүй. Нууц үгээ дээд хэсгийн цэснээс солино."));
        verify(factors, never()).reset("t_sa", "t_sa");

        // a reviewer may not reset anyone's
        stored.put("t_dev", new SecondFactorRepository.Factor(DEV_SECRET, SET_UP, 0));
        var reviewer = signIn("t_dev");
        mvc.perform(postJson("/api/admin/accounts/t_sa/second-factor/reset", "", reviewer, csrfOf(me(reviewer))))
                .andExpect(status().isForbidden());
    }
}
