-- Schema for Mongolian traffic-law RAG.
--
-- Two design points that matter:
--
-- 1. Lexical search uses pg_trgm, not tsvector. Postgres has no Mongolian text
--    search configuration, and the 'simple' config does no stemming — so
--    'хууль', 'хуулийн' and 'хуулиар' become three unrelated lexemes and
--    to_tsquery('хууль') misses two of them. Trigram similarity recovers the
--    shared stem without a morphological analyser.
--
-- 2. Penalties live in their own table with an integer unit_count, never a MNT
--    figure and never free text. The chatbot must read amounts from here, not
--    from the article prose.

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- ---------------------------------------------------------------- laws
CREATE TABLE law (
    id              TEXT PRIMARY KEY,          -- 'zorchil', 'durem', ...
    name_mn         TEXT NOT NULL,
    source_url      TEXT NOT NULL,
    fetched_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    is_consolidated BOOLEAN NOT NULL DEFAULT true
);

-- ---------------------------------------------------------------- chunks
CREATE TABLE chunk (
    chunk_id          TEXT PRIMARY KEY,        -- 'zorchil:14.7:p5'
    law_id            TEXT NOT NULL REFERENCES law(id) ON DELETE CASCADE,
    article           TEXT NOT NULL,           -- '14.7'
    part              TEXT,                    -- '5'
    heading           TEXT,
    heading_path      TEXT,
    text              TEXT NOT NULL,
    amendment_notes   JSONB NOT NULL DEFAULT '[]'::jsonb,
    last_amended_year INT,
    in_force_from     DATE,
    in_force_to       DATE,                    -- NULL = currently in force
    embedding         vector(1024),            -- match your model's dimension
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Dense ANN. At ~3k chunks the index-then-insert cost is negligible, so it is
-- created here for simplicity. If the corpus grows past ~100k chunks, drop it
-- before embed_load.py and recreate after: HNSW build on a loaded table is far
-- faster than row-by-row maintenance.
CREATE INDEX chunk_embedding_hnsw ON chunk
    USING hnsw (embedding vector_cosine_ops)
    WITH (m = 16, ef_construction = 64);

-- Lexical. GIN + trigram handles Mongolian suffixing.
CREATE INDEX chunk_text_trgm ON chunk USING gin (text gin_trgm_ops);
CREATE INDEX chunk_heading_trgm ON chunk USING gin (heading_path gin_trgm_ops);

CREATE INDEX chunk_law_article ON chunk (law_id, article);
CREATE INDEX chunk_in_force ON chunk (in_force_to) WHERE in_force_to IS NULL;

-- ---------------------------------------------------------------- penalties
CREATE TYPE penalty_subject AS ENUM ('individual', 'legal_entity',
                                     'permit_holder', 'unknown');

CREATE TABLE penalty (
    id            BIGSERIAL PRIMARY KEY,
    chunk_id      TEXT NOT NULL REFERENCES chunk(chunk_id) ON DELETE CASCADE,
    law_id        TEXT NOT NULL,
    article       TEXT NOT NULL,
    part          TEXT,
    subject       penalty_subject NOT NULL,
    unit_count    INT NOT NULL CHECK (unit_count > 0),
    -- non-monetary consequences that accompany the fine
    licence_suspension_months INT,
    detention_days_min INT,
    detention_days_max INT,
    confiscation  BOOLEAN NOT NULL DEFAULT false,
    raw_excerpt   TEXT NOT NULL,
    -- Optional bookkeeping for anyone who does check a row against the law.
    -- NOT a serving gate: calculatePenalty serves every row as an estimate
    -- (INSTITUTIONAL_QUESTIONS.md, decision 3).
    verified_by   TEXT,
    verified_at   TIMESTAMPTZ
);

CREATE INDEX penalty_lookup ON penalty (law_id, article, subject);

-- MNT per нэгж. Statutory value — changing it must never require re-ingest.
-- The tool layer reads the newest row whose valid_from <= today, so a future
-- change can be inserted ahead of time and takes effect on its own.
CREATE TABLE config (
    key        TEXT NOT NULL,
    value      TEXT NOT NULL,
    valid_from DATE NOT NULL,
    note       TEXT,
    PRIMARY KEY (key, valid_from)
);
-- Source: Зөрчлийн тухай хууль 3.4 дүгээр зүйлийн 3 дахь хэсэг — "нэг
-- торгуулийн нэгж нь нэг мянган төгрөгтэй тэнцүү байна" (corpus chunk
-- zorchil:3.4:p1). Article 3.4 part 2 (the fine RANGE, not the unit value)
-- was amended on 2026-07-03 with effect from 2026-11-01; re-read the article
-- then and add a new row here if the unit value moved too.
INSERT INTO config (key, value, valid_from, note) VALUES
    ('mnt_per_unit', '1000', '2017-07-01',
     'Зөрчлийн тухай хууль 3.4.3: 1 нэгж = 1000 төгрөг. Re-check after 2026-11-01.');

-- ---------------------------------------------------------------- audit
-- Every answer is logged with the exact chunks it was grounded in. This is
-- the internal review mechanism and your regression corpus. No outside body
-- signs off on answers (INSTITUTIONAL_QUESTIONS.md, decision 2), so how often
-- the ungrounded ones get read is our own choice.
CREATE TABLE qa_log (
    id             BIGSERIAL PRIMARY KEY,
    session_id     UUID NOT NULL,
    asked_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    question       TEXT NOT NULL,          -- PII-redacted before insert
    rewritten_query TEXT,
    retrieved_ids  TEXT[] NOT NULL,
    cited_ids      TEXT[] NOT NULL,
    answer         JSONB NOT NULL,
    model          TEXT NOT NULL,
    grounded       BOOLEAN,
    refused        BOOLEAN NOT NULL DEFAULT false,
    latency_ms     INT,
    feedback       SMALLINT                -- -1 / NULL / +1
);
CREATE INDEX qa_log_time ON qa_log (asked_at DESC);
CREATE INDEX qa_log_ungrounded ON qa_log (asked_at DESC) WHERE grounded IS FALSE;
