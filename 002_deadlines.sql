-- Migration 002: deadlines and curated procedures.
--
-- Apply AFTER init.sql (needs chunk and pg_trgm), then re-run embed_load.py:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 002_deadlines.sql
--
-- The product is advice, not a fine calculator. That makes deadlines the
-- highest-stakes structured data in the system: a wrong fine amount costs
-- someone money they can dispute, a wrong appeal deadline costs them the right
-- to dispute at all. Under decision 3 (INSTITUTIONAL_QUESTIONS.md) there is no
-- named human verifier, so rows are served as parsed and labelled as estimates,
-- the same as penalty. verified_by / verified_at are optional bookkeeping, not
-- a serving gate. That makes deadlines.py the thing to keep testing, and
-- review_queue the team's own spot-check list after every load.

CREATE TYPE deadline_kind AS ENUM (
    'appeal', 'pay_fine', 'notify_insurer', 'report_accident',
    'register_vehicle', 'submit_document', 'other');

CREATE TYPE day_basis AS ENUM ('calendar', 'working');

CREATE TABLE deadline (
    id            BIGSERIAL PRIMARY KEY,
    chunk_id      TEXT NOT NULL REFERENCES chunk(chunk_id) ON DELETE CASCADE,
    law_id        TEXT NOT NULL,
    article       TEXT NOT NULL,
    part          TEXT,
    kind          deadline_kind NOT NULL,
    duration_value INT NOT NULL CHECK (duration_value > 0),
    duration_unit TEXT NOT NULL CHECK (duration_unit IN ('day','week','month','year')),
    -- Working days are NOT calendar days. Conflating them shifts a five-day
    -- window by two days on a real calendar, which is the difference between
    -- a filed appeal and a lost right.
    day_basis     day_basis NOT NULL DEFAULT 'calendar',
    -- When the clock starts. A deadline without its trigger is unusable:
    -- "15 days" means nothing without "from receipt of the notice".
    trigger_event TEXT,
    -- What happens if the window is missed. Points at the article that says so.
    consequence_chunk_id TEXT REFERENCES chunk(chunk_id),
    raw_excerpt   TEXT NOT NULL,
    verified_by   TEXT,
    verified_at   TIMESTAMPTZ
);

CREATE INDEX deadline_kind_idx ON deadline (kind);
CREATE INDEX deadline_article ON deadline (law_id, article);
CREATE INDEX deadline_unverified ON deadline (id) WHERE verified_at IS NULL;

-- ------------------------------------------------------------- procedures
-- Hand-written, not extracted. Some of what people most need to know ("go to
-- this office, bring these documents") is operational practice that appears in
-- no law text. Retrieval cannot invent it, so it has to be authored and owned.
-- Decision 2 means the police office is not the author: the team writes these
-- from published guidance and sets reviewed_at only after a second person has
-- checked every step against its citation_chunk_ids. getProcedure serves only
-- reviewed rows — a procedure nobody has read is worse than none.
CREATE TABLE procedure (
    id            TEXT PRIMARY KEY,          -- 'appeal_camera_fine'
    topic_mn      TEXT NOT NULL,
    summary_mn    TEXT NOT NULL,
    steps_mn      JSONB NOT NULL,            -- ordered array of strings
    -- Articles backing this procedure. Every step should trace to one.
    citation_chunk_ids TEXT[] NOT NULL DEFAULT '{}',
    deadline_ids  BIGINT[] NOT NULL DEFAULT '{}',
    office_note_mn TEXT,
    author        TEXT NOT NULL,
    reviewed_by   TEXT,
    reviewed_at   TIMESTAMPTZ,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX procedure_topic_trgm ON procedure USING gin (topic_mn gin_trgm_ops);
CREATE INDEX procedure_reviewed ON procedure (id) WHERE reviewed_at IS NOT NULL;

-- ------------------------------------------------------------- review queue
-- One view over both parsed tables for whoever spot-checks a load. Not a
-- gate (decision 3); a to-read list. Deadlines first when time is short.
CREATE VIEW review_queue AS
    SELECT 'penalty' AS kind, p.id::TEXT AS row_id, p.law_id, p.article, p.part,
           p.unit_count::TEXT AS value, p.raw_excerpt, c.text AS article_text
    FROM penalty p JOIN chunk c ON c.chunk_id = p.chunk_id
    WHERE p.verified_at IS NULL
UNION ALL
    SELECT 'deadline', d.id::TEXT, d.law_id, d.article, d.part,
           d.duration_value || ' ' || d.duration_unit ||
             CASE WHEN d.day_basis = 'working' THEN ' (ажлын)' ELSE '' END,
           d.raw_excerpt, c.text
    FROM deadline d JOIN chunk c ON c.chunk_id = d.chunk_id
    WHERE d.verified_at IS NULL;
