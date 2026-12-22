-- Migration 003: two-stage review.
--
-- Apply AFTER 002_deadlines.sql:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 003_review.sql
--
-- The office confirmed a police official will do the legal sign-off (see
-- INSTITUTIONAL_QUESTIONS.md — note that this supersedes the earlier "no
-- verifier" answer recorded there). That makes their time the binding
-- constraint on the whole product, so the workflow is split in two rather
-- than handing them the raw parser output:
--
--   stage 1  qa_by / qa_at            developer. Did the parser read the text
--                                     correctly? Catches parse garbage so the
--                                     official never sees it.
--   stage 2  verified_by / verified_at  police official. Is this the right
--                                     provision, still in force, and applied
--                                     this way in practice?
--
-- Only stage 2 opens the gate (app.review.gate=true in the backend). A
-- developer checking their own parser is QA, not authorisation — the
-- 500-read-as-600, part-6-stored-as-part-1 and officer's-appeal-as-citizen's
-- bugs were all found by the person who wrote the parser, which shows the
-- check has value and also that it is not sufficient.
--
-- embed_load.py preserves these columns across a reload by matching rows on
-- (chunk, part, subject, amount) / (chunk, part, kind, duration), so a
-- re-parse does not throw review work away.

ALTER TABLE penalty
    ADD COLUMN qa_by         TEXT,
    ADD COLUMN qa_at         TIMESTAMPTZ,
    ADD COLUMN rejected_by   TEXT,
    ADD COLUMN rejected_at   TIMESTAMPTZ,
    ADD COLUMN reject_reason TEXT;

ALTER TABLE deadline
    ADD COLUMN qa_by         TEXT,
    ADD COLUMN qa_at         TIMESTAMPTZ,
    ADD COLUMN rejected_by   TEXT,
    ADD COLUMN rejected_at   TIMESTAMPTZ,
    ADD COLUMN reject_reason TEXT;

COMMENT ON COLUMN penalty.verified_at IS
    'Legal sign-off by an authorised official. NOT developer QA — see qa_at.';
COMMENT ON COLUMN deadline.verified_at IS
    'Legal sign-off by an authorised official. NOT developer QA — see qa_at.';

-- Rejected rows leave the queue permanently and are never served.
CREATE INDEX penalty_pending  ON penalty  (id) WHERE verified_at IS NULL AND rejected_at IS NULL;
CREATE INDEX deadline_pending ON deadline (id) WHERE verified_at IS NULL AND rejected_at IS NULL;

-- The 002 view has different columns and types (row_id was TEXT); Postgres
-- refuses to REPLACE a view whose column list changes, so drop it first.
DROP VIEW IF EXISTS review_queue;

CREATE VIEW review_queue AS
    SELECT 'penalty'::TEXT AS kind, p.id AS row_id, p.law_id, p.article, p.part,
           p.unit_count::TEXT AS value,
           'нэгж'::TEXT AS value_unit,
           p.subject::TEXT AS detail,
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

-- Progress, for knowing when the product can actually open.
CREATE OR REPLACE VIEW review_progress AS
    SELECT 'penalty' AS kind,
           count(*) FILTER (WHERE verified_at IS NOT NULL) AS signed_off,
           count(*) FILTER (WHERE rejected_at IS NOT NULL) AS rejected,
           count(*) FILTER (WHERE verified_at IS NULL AND rejected_at IS NULL
                              AND qa_at IS NOT NULL) AS ready_for_official,
           count(*) FILTER (WHERE qa_at IS NULL AND rejected_at IS NULL) AS needs_qa
    FROM penalty
UNION ALL
    SELECT 'deadline',
           count(*) FILTER (WHERE verified_at IS NOT NULL),
           count(*) FILTER (WHERE rejected_at IS NOT NULL),
           count(*) FILTER (WHERE verified_at IS NULL AND rejected_at IS NULL
                              AND qa_at IS NOT NULL),
           count(*) FILTER (WHERE qa_at IS NULL AND rejected_at IS NULL)
    FROM deadline;
