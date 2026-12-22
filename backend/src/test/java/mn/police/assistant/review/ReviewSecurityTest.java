package mn.police.assistant.review;

import mn.police.assistant.chat.ChatController;
import mn.police.assistant.chat.ChatService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The review desk is locked by account and role; the citizen chat is not. */
@WebMvcTest(controllers = {ReviewController.class, ChatController.class})
@Import(ReviewSecurityConfig.class)
class ReviewSecurityTest {

    @Autowired MockMvc mvc;
    @MockitoBean JdbcClient jdbc;
    @MockitoBean ChatService chat;

    static final String APPROVE = "{\"kind\":\"penalty\",\"rowId\":1,\"action\":\"approve\"}";

    @Test
    void anonymousCannotReachTheDesk() throws Exception {
        mvc.perform(get("/review.html"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Basic realm=\"review\""));
        mvc.perform(get("/api/review/queue")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/review/history")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/review/history/provision?kind=penalty&rowId=1")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/review/decide").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(APPROVE))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(jdbc);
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
    @WithMockUser(username = "dev", roles = "QA")
    void developerCannotSignOff() throws Exception {
        mvc.perform(post("/api/review/decide").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(APPROVE))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(ReviewController.FORBIDDEN));
        verifyNoInteractions(jdbc);
    }

    @Test
    @WithMockUser(username = "bat", roles = "OFFICIAL")
    void officialCannotQa() throws Exception {
        mvc.perform(post("/api/review/decide").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"penalty\",\"rowId\":1,\"action\":\"qa_pass\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(jdbc);
    }

    @Test
    @WithMockUser(username = "bat", roles = "OFFICIAL")
    void aDecisionWithoutTheCsrfTokenIsRefused() throws Exception {
        mvc.perform(post("/api/review/decide").contentType(MediaType.APPLICATION_JSON).content(APPROVE))
                .andExpect(status().isForbidden());
        verifyNoInteractions(jdbc);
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
        verifyNoInteractions(jdbc);
    }
}
