package mn.police.assistant.law;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;

/** The laws in the corpus: rows of {@code law} (init.sql), written by embed_load.py. */
@Repository
public class LawRepository {

    private final JdbcClient jdbc;

    public LawRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /**
     * One law as the citizen site names and links it. {@code fetchedAt} is
     * when its text was last taken from {@code sourceUrl}.
     */
    public record Law(String id, String nameMn, String sourceUrl, OffsetDateTime fetchedAt) {}

    public List<Law> list() {
        return jdbc.sql("""
                        SELECT id, name_mn, source_url, fetched_at FROM law
                        ORDER BY id
                        """)
                .query((rs, n) -> new Law(
                        rs.getString("id"),
                        rs.getString("name_mn"),
                        rs.getString("source_url"),
                        rs.getObject("fetched_at", OffsetDateTime.class)))
                .list();
    }
}
