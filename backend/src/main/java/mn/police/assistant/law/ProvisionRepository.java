package mn.police.assistant.law;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * The stored text of the laws, as the citizen site shows it in full: rows of
 * {@code chunk} (init.sql) that are in force. A long article is stored as
 * several chunks, one per run of parts; {@link LawBooks} puts them back
 * together.
 */
@Repository
public class ProvisionRepository {

    /**
     * One chunk. {@code part} is where a sub-chunk starts ('7', '1.2.11'), null
     * for an article stored whole. {@code headingPath} is the line the loader
     * repeats at the top of every sub-chunk.
     */
    public record Provision(String article, String part, String heading, String headingPath, String text) {}

    private final JdbcClient jdbc;

    public ProvisionRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** Every chunk of a law that is in force, in no particular order. */
    public List<Provision> inForce(String lawId) {
        return jdbc.sql("""
                        SELECT article, part, heading, heading_path, text FROM chunk
                        WHERE law_id = :law AND in_force_to IS NULL
                        """)
                .param("law", lawId)
                .query((rs, n) -> new Provision(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5)))
                .list();
    }

    /** The chunks of one article that are in force, in no particular order. */
    public List<Provision> inForce(String lawId, String article) {
        return jdbc.sql("""
                        SELECT article, part, heading, heading_path, text FROM chunk
                        WHERE law_id = :law AND article = :article AND in_force_to IS NULL
                        """)
                .param("law", lawId).param("article", article)
                .query((rs, n) -> new Provision(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5)))
                .list();
    }
}
