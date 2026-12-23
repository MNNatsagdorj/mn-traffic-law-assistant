package mn.police.assistant.tools;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Every query behind a fine amount: the penalty rows parsed from the law and
 * the statutory unit (нэгж) they are denominated in. {@link LawTools} turns
 * the rows of a provision into the range it tells the model; the citizen
 * site's list of fines reads them through {@link #listed}.
 */
@Repository
public class PenaltyRepository {

    /** One sanction as a provision states it; the licence and detention terms are null where it names none. */
    public record Row(int units, boolean licenceDeprived, Integer licenceMin, Integer licenceMax,
                      Integer detentionMin, Integer detentionMax, boolean verified) {}

    private final JdbcClient jdbc;

    public PenaltyRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    /**
     * Төгрөг per unit: the newest rate that is already in force. A
     * future-dated row (a unit change enacted but not yet effective) must not
     * be served early.
     */
    public long mntPerUnit() {
        return Long.parseLong(jdbc
                .sql("SELECT value FROM config WHERE key='mnt_per_unit' "
                   + "AND valid_from <= CURRENT_DATE "
                   + "ORDER BY valid_from DESC LIMIT 1")
                .query(String.class).single());
    }

    /**
     * One sanction of an article as the citizen site's list shows it: the
     * part it is stated in, whom it applies to (a penalty_subject value), and
     * its terms.
     */
    public record Listed(String part, String subject, int units, boolean licenceDeprived,
                         Integer licenceMin, Integer licenceMax, Integer detentionMin, Integer detentionMax,
                         boolean confiscation, boolean verified) {}

    /**
     * Every sanction of one article, for the list of fines. A rejected row is
     * never returned.
     *
     * @param verifiedOnly only rows an official signed off (app.review.gate)
     */
    public List<Listed> listed(String law, String article, boolean verifiedOnly) {
        return jdbc.sql("""
                SELECT part, subject::text, unit_count, licence_deprived,
                       licence_months_min, licence_months_max,
                       detention_days_min, detention_days_max, confiscation,
                       (verified_at IS NOT NULL) AS verified
                FROM penalty
                WHERE law_id=:law AND article=:article
                  AND rejected_at IS NULL
                  AND (NOT :gate OR verified_at IS NOT NULL)
                ORDER BY id
                """)
                .param("law", law).param("article", article)
                .param("gate", verifiedOnly)
                .query((rs, n) -> new Listed(rs.getString(1), rs.getString(2), rs.getInt(3),
                        rs.getBoolean(4),
                        (Integer) rs.getObject(5), (Integer) rs.getObject(6),
                        (Integer) rs.getObject(7), (Integer) rs.getObject(8),
                        rs.getBoolean(9), rs.getBoolean(10)))
                .list();
    }

    /**
     * The sanctions one article states for one subject. A rejected row is
     * never returned.
     *
     * @param subject      a penalty_subject value (init.sql); anything else fails the CAST
     * @param part         as stored in penalty.part, or null for every part. A
     *                     part matches itself and its items: '5' matches 5,
     *                     5.1 and 5.3, and not 50
     * @param verifiedOnly only rows an official signed off (app.review.gate)
     */
    public List<Row> rows(String law, String article, String subject, String part, boolean verifiedOnly) {
        return jdbc.sql("""
                SELECT unit_count, licence_deprived, licence_months_min,
                       licence_months_max, detention_days_min, detention_days_max,
                       (verified_at IS NOT NULL) AS verified
                FROM penalty
                WHERE law_id=:law AND article=:article AND subject=CAST(:subj AS penalty_subject)
                  AND (:anyPart OR part = :part OR starts_with(part, :part || '.'))
                  AND rejected_at IS NULL
                  AND (NOT :gate OR verified_at IS NOT NULL)
                """)
                .param("law", law).param("article", article)
                .param("subj", subject)
                .param("anyPart", part == null)
                .param("part", part == null ? "" : part)
                .param("gate", verifiedOnly)
                .query((rs, n) -> new Row(rs.getInt(1), rs.getBoolean(2),
                        (Integer) rs.getObject(3), (Integer) rs.getObject(4),
                        (Integer) rs.getObject(5), (Integer) rs.getObject(6),
                        rs.getBoolean(7)))
                .list();
    }
}
