package mn.police.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Writes the API description the two sites build their types from:
 * {@code api/openapi.json} at the repository root. web-admin and web-citizen
 * turn it into TypeScript ({@code npm run gen:api}), so a changed record or
 * endpoint shows up as a type error there, and as a diff of this file here.
 *
 * <p>No database, model or redis is needed: nothing connects at startup.
 */
@SpringBootTest(properties = "springdoc.api-docs.enabled=true")
@AutoConfigureMockMvc
class OpenApiSpecTest {

    static final Path SPEC = Path.of("..", "api", "openapi.json");

    @Autowired MockMvc mvc;

    @Test
    void writesTheSpecTheSitesAreBuiltFrom() throws Exception {
        String body = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        ObjectMapper m = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        ObjectNode spec = (ObjectNode) m.readTree(body);
        // The test's own host, not where the sites reach the API (same origin).
        spec.remove("servers");
        assertThat(spec.at("/paths").fieldNames()).toIterable().contains(
                "/api/auth/me", "/api/auth/login", "/api/auth/logout",
                "/api/review/queue", "/api/review/decide", "/api/review/history",
                "/api/chat", "/api/chat/stream", "/api/laws");

        Files.createDirectories(SPEC.getParent());
        String text = m.writeValueAsString(spec).replace("\r\n", "\n") + "\n";
        Files.writeString(SPEC, text, StandardCharsets.UTF_8);
    }
}
