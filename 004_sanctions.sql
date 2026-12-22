-- Migration 004: non-monetary sanctions on penalty rows.
--
-- Apply AFTER 003_review.sql, then re-run embed_load.py:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 004_sanctions.sql
--
-- init.sql had licence_suspension_months and detention_days_min/max, but no
-- parser filled them, so calculatePenalty never reported them. For drunk
-- driving (Зөрчлийн тухай хууль 14.7 part 5.3) that dropped the heavier half
-- of the sanction: a one-year licence deprivation and, as the alternative to
-- the fine, 7–30 days of detention.
--
-- The law states a licence term four ways: fixed ("нэг жилийн"), an upper
-- bound ("хоёр жил хүртэл"), a range ("зургаан сараас хоёр жил хүртэл"), and
-- no term at all ("жолоодох эрхийг хасаж"). One INT column cannot hold that,
-- so the term becomes min/max and deprivation itself becomes a flag.
--
-- embed_load.py includes these columns in the key it uses to carry review
-- decisions across a reload: a row whose sanction changed is a different
-- claim and must be reviewed again.

ALTER TABLE penalty RENAME COLUMN licence_suspension_months TO licence_months_max;
ALTER TABLE penalty
    ADD COLUMN licence_months_min INT,
    ADD COLUMN licence_deprived BOOLEAN NOT NULL DEFAULT false;

COMMENT ON COLUMN penalty.licence_months_max IS
    'Upper bound of the driving-licence deprivation term in months; NULL with licence_deprived = no term stated.';
COMMENT ON COLUMN penalty.licence_months_min IS
    'Lower bound in months; NULL for "... хүртэл" (up to) wording.';
COMMENT ON COLUMN penalty.detention_days_min IS
    'Detention (баривчлах), the alternative to the fine in Зөрчлийн тухай хууль.';

-- The official must see what calculatePenalty will serve, so the review desk
-- shows the sanctions next to the subject. Same columns and types as 003,
-- so the view can be replaced in place.
CREATE OR REPLACE VIEW review_queue AS
    SELECT 'penalty'::TEXT AS kind, p.id AS row_id, p.law_id, p.article, p.part,
           p.unit_count::TEXT AS value,
           'нэгж'::TEXT AS value_unit,
           p.subject::TEXT
             || CASE WHEN p.licence_deprived THEN
                  ' · жолоодох эрх хасах: ' ||
                  CASE WHEN p.licence_months_max IS NULL THEN 'хугацаа заагаагүй'
                       WHEN p.licence_months_min IS NULL THEN p.licence_months_max || ' сар хүртэл'
                       WHEN p.licence_months_min = p.licence_months_max THEN p.licence_months_max || ' сар'
                       ELSE p.licence_months_min || '–' || p.licence_months_max || ' сар' END
                ELSE '' END
             || CASE WHEN p.detention_days_max IS NOT NULL THEN
                  ' · эсхүл баривчлах: ' || COALESCE(p.detention_days_min || '–', '')
                  || p.detention_days_max || ' хоног'
                ELSE '' END AS detail,
           p.raw_excerpt, c.text AS article_text, c.heading_path,
           l.source_url, p.qa_at IS NOT NULL AS qa_done
    FROM penalty p
    JOIN chunk c ON c.chunk_id = p.chunk_id
    JOIN law l ON l.id = p.law_id
    WHERE p.verified_at IS NULL AND p.rejected_at IS NULL
UNION ALL
    SELECT 'deadline', d.id, d.law_id, d.article, d.part,
           d.duration_value::TEXT,
           d.duration_unit || CASE WHEN d.day_basis = 'working'
                                   THEN ' (ажлын)' ELSE '' END,
           d.kind::TEXT || COALESCE(' · ' || d.trigger_event, ''),
           d.raw_excerpt, c.text, c.heading_path,
           l.source_url, d.qa_at IS NOT NULL
    FROM deadline d
    JOIN chunk c ON c.chunk_id = d.chunk_id
    JOIN law l ON l.id = d.law_id
    WHERE d.verified_at IS NULL AND d.rejected_at IS NULL;
