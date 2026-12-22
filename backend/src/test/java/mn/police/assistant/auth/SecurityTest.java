package mn.police.assistant.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import mn.police.assistant.chat.ChatController;
import mn.police.assistant.chat.ChatService;
import mn.police.assistant.review.ReviewController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import mn.police.assistant.review.ReviewRepository;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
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
 * locked by account and role, the citizen chat is open, anything else is shut.
 * Requests carry the session and the CSRF token the way the site does: the
 * token comes from /api/auth/me, never from a test helper, except where a test
 * is about the role check rather than the token.
 */
@WebMvcTest(controllers = {AuthController.class, ReviewController.class, ChatController.class})
@Import(SecurityConfig.class)
class SecurityTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean ReviewRepository reviews;
    @MockitoBean ChatService chat;
    @MockitoBean UserDetailsService reviewers;

    static final String PASSWORD = "correct horse battery staple";
    static final String APPROVE = "{\"kind\":\"penalty\",\"rowId\":1,\"action\":\"approve\"}";

    @BeforeEach
    void accounts() {
        String hash = new BCryptPasswordEncoder().encode(PASSWORD);
        doThrow(new UsernameNotFoundException("no active reviewer")).when(reviewers).loadUserByUsername(anyString());
        doReturn(new StaffUser("t_dev", hash, "qa", "Dev Name")).when(reviewers).loadUserByUsername("t_dev");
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
    void basicAuthIsNotAcceptedAndNoBrowserDialogIsAskedFor() throws Exception {
        mvc.perform(get("/api/review/queue").with(httpBasic("t_dev", PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("WWW-Authenticate"));
        verifyNoInteractions(reviews);
    }

    @Test
    void anonymousCannotReachTheDesk() throws Exception {
        mvc.perform(get("/api/review/queue")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/review/progress")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/review/history")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/review/history/provision?kind=penalty&rowId=1")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/review/decide").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(APPROVE))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(reviews);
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
        when(chat.answer(anyString())).thenThrow(new ResponseStatusException(HttpStatus.I_AM_A_TEAPOT));
        mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"Торгууль хэд вэ?\"}"))
                .andExpect(status().isIAmATeapot());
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
}
