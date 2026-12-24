-- Migration 011: reviewed answers to frequent questions.
--
-- Apply AFTER 010_refusal_reason.sql, as the owner:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 011_faq.sql
-- Safe to re-run. Re-running 007 resets the backend role's grants to 007's
-- list, so re-run 008, 009, 010 and this file after it.
--
-- The model on a small graphics card answers the same questions again and
-- again, slowly, and often wrongly or not at all (README, items 32 and 33).
-- Staff write the answer to such a question once; an official who did not
-- write it approves it; the chat then serves it, at once and without the
-- model, to a question close enough to it (FaqService, app.faq.*).
--
-- The rules are held here, by the trigger, and not only by the backend:
--   - a qa or official account writes and edits; the backend names it in
--     faq.changed_by, as it names a reviewer in review_actor (006);
--   - only an official approves, and not an answer they wrote or last
--     edited: four eyes on every answer served;
--   - an edit makes an answer a draft again, approved or not: what is served
--     is what was approved;
--   - an approved answer can be sent back to draft unedited (reopened), for
--     when the law it rests on changed but the answer still holds: it is then
--     approved again, by an official who did not write it;
--   - an official retires an answer; nothing is deleted by the backend.
-- Who wrote, approved and retired, and when, is set by the trigger from
-- changed_by, never by the backend: it cannot write those columns.
--
-- Every change appends one faq_event with the answer as it stood after it,
-- so "who approved this text, and was it changed since?" has an answer.
-- Append-only, as review_event (006) and account_event (008).
--
-- An answer is matched by its question and by other wordings of it, the ways
-- people actually ask it (wordings): an embedding of each (embeddings, the
-- question's first). Measured with bge-m3, one wording does not reach the
-- similarity a paraphrase needs to be told from a near miss (README).
--
-- An answer rests on provisions (chunk_ids). Approval records the text of
-- those provisions as it stood (basis, an md5 of it): the chat serves the
-- answer only while every one of them is in force with that same text. A
-- corpus refresh rewrites an amended provision under the same chunk_id
-- (embed_load.py), so a repeal or an amendment stops the answer being served
-- until someone reopens and an official approves it again.

BEGIN;

CREATE OR REPLACE FUNCTION append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

-- The text of these provisions as it stands, as one md5; NULL unless every
-- one of them is in force.
CREATE OR REPLACE FUNCTION faq_basis(ids text[]) RETURNS text
LANGUAGE sql STABLE
SET search_path = public, pg_temp
AS $$
    SELECT CASE WHEN count(*) = cardinality(ids)
                THEN md5(string_agg(c.text, E'\n' ORDER BY u.ord)) END
    FROM unnest(ids) WITH ORDINALITY AS u(id, ord)
    JOIN chunk c ON c.chunk_id = u.id AND c.in_force_to IS NULL
$$;

-- Every wording 5 to 300 characters, at most ten of them.
CREATE OR REPLACE FUNCTION faq_wordings_ok(w text[]) RETURNS boolean
LANGUAGE sql IMMUTABLE
AS $$
    SELECT cardinality(w) <= 10
       AND NOT EXISTS (SELECT 1 FROM unnest(w) AS x WHERE char_length(btrim(x)) NOT BETWEEN 5 AND 300)
$$;

CREATE TABLE IF NOT EXISTS faq (
    id           BIGSERIAL PRIMARY KEY,
    question     TEXT NOT NULL CHECK (char_length(btrim(question)) BETWEEN 5 AND 300),
    -- other ways the same question is asked; matched, not shown
    wordings     TEXT[] NOT NULL DEFAULT '{}' CHECK (faq_wordings_ok(wordings)),
    answer       TEXT NOT NULL CHECK (char_length(btrim(answer)) BETWEEN 5 AND 1500),
    chunk_ids    TEXT[] NOT NULL CHECK (cardinality(chunk_ids) BETWEEN 1 AND 8),
    -- bge-m3 of the question, then of each wording, as the chat embeds a
    -- citizen's question (EmbeddingClient)
    embeddings   vector(1024)[] NOT NULL CHECK (cardinality(embeddings) = 1 + cardinality(wordings)),
    status       TEXT NOT NULL DEFAULT 'draft' CHECK (status IN ('draft', 'approved', 'retired')),
    written_by   TEXT NOT NULL,
    written_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    approved_by  TEXT,
    approved_at  TIMESTAMPTZ,
    -- faq_basis(chunk_ids) when it was approved
    basis        TEXT,
    retired_by   TEXT,
    retired_at   TIMESTAMPTZ,
    changed_by   TEXT,
    CHECK (status <> 'approved' OR (approved_by IS NOT NULL AND approved_at IS NOT NULL
                                    AND basis IS NOT NULL AND approved_by <> written_by))
);
COMMENT ON COLUMN faq.changed_by IS
    'Write-only: the backend names the account making the change; log_faq_event() records and clears it.';
COMMENT ON COLUMN faq.written_by IS 'Who wrote the text as it stands, or last edited it. Set by the trigger.';
COMMENT ON COLUMN faq.basis IS
    'md5 of the cited provisions'' text when approved (faq_basis). Served only while it still matches.';

CREATE TABLE IF NOT EXISTS faq_event (
    id         BIGSERIAL PRIMARY KEY,
    at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    faq_id     BIGINT NOT NULL,
    event      TEXT NOT NULL CHECK (event IN ('written', 'edited', 'approved', 'reopened',
                                              'retired', 'deleted')),
    source     TEXT NOT NULL CHECK (source IN ('desk', 'db')),
    actor      TEXT NOT NULL,
    -- the answer as it stood after the event ('deleted': before)
    question   TEXT NOT NULL,
    wordings   TEXT[] NOT NULL,
    answer     TEXT NOT NULL,
    chunk_ids  TEXT[] NOT NULL,
    status     TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS faq_event_faq ON faq_event (faq_id, at DESC);

DROP TRIGGER IF EXISTS faq_event_no_change ON faq_event;
CREATE TRIGGER faq_event_no_change BEFORE UPDATE OR DELETE ON faq_event
    FOR EACH ROW EXECUTE FUNCTION append_only();
DROP TRIGGER IF EXISTS faq_event_no_truncate ON faq_event;
CREATE TRIGGER faq_event_no_truncate BEFORE TRUNCATE ON faq_event
    FOR EACH STATEMENT EXECUTE FUNCTION append_only();

CREATE OR REPLACE FUNCTION log_faq_event() RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    app       CONSTANT boolean := session_user = 'traffic_app';
    who       text;
    who_role  text;
    src       text;
    ev        text;
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF app THEN
            RAISE EXCEPTION 'answers are retired, not deleted';
        END IF;
        INSERT INTO faq_event (faq_id, event, source, actor, question, wordings, answer, chunk_ids, status)
        VALUES (OLD.id, 'deleted', 'db', session_user, OLD.question, OLD.wordings, OLD.answer,
                OLD.chunk_ids, OLD.status);
        RETURN OLD;
    END IF;

    who := NEW.changed_by;
    NEW.changed_by := NULL;
    IF who IS NOT NULL THEN
        SELECT role INTO who_role FROM reviewer WHERE username = who AND disabled_at IS NULL;
        IF who_role IS NULL OR who_role NOT IN ('qa', 'official') THEN
            RAISE EXCEPTION 'changed_by % is not an active reviewer', who;
        END IF;
        src := 'desk';
    ELSIF app THEN
        RAISE EXCEPTION 'the backend must name the account making the change (changed_by)';
    ELSE
        src := 'db';
        who := session_user;
    END IF;

    -- clock_timestamp(), not now(): written_at is the version an edit or an
    -- approval names (FaqRepository), and now() is the same for every
    -- statement of a transaction.
    IF TG_OP = 'INSERT' THEN
        NEW.status := 'draft';
        NEW.written_by := who;
        NEW.written_at := clock_timestamp();
        NEW.approved_by := NULL; NEW.approved_at := NULL; NEW.basis := NULL;
        NEW.retired_by := NULL;  NEW.retired_at := NULL;
        ev := 'written';
    ELSIF NEW.question IS DISTINCT FROM OLD.question
          OR NEW.wordings IS DISTINCT FROM OLD.wordings
          OR NEW.answer IS DISTINCT FROM OLD.answer
          OR NEW.chunk_ids IS DISTINCT FROM OLD.chunk_ids THEN
        -- What is served is what was approved: a change is a draft again.
        NEW.status := 'draft';
        NEW.written_by := who;
        NEW.written_at := clock_timestamp();
        NEW.approved_by := NULL; NEW.approved_at := NULL; NEW.basis := NULL;
        NEW.retired_by := NULL;  NEW.retired_at := NULL;
        ev := 'edited';
    ELSIF NEW.status IS DISTINCT FROM OLD.status THEN
        IF NEW.status = 'approved' AND OLD.status = 'draft' THEN
            IF src = 'desk' AND who_role <> 'official' THEN
                RAISE EXCEPTION 'only an official approves an answer';
            END IF;
            IF who = OLD.written_by THEN
                RAISE EXCEPTION 'an answer is approved by someone other than who wrote it';
            END IF;
            NEW.basis := faq_basis(NEW.chunk_ids);
            IF NEW.basis IS NULL THEN
                RAISE EXCEPTION 'a provision this answer cites is not in force';
            END IF;
            NEW.approved_by := who;
            NEW.approved_at := clock_timestamp();
            ev := 'approved';
        ELSIF NEW.status = 'draft' AND OLD.status = 'approved' THEN
            NEW.approved_by := NULL; NEW.approved_at := NULL; NEW.basis := NULL;
            ev := 'reopened';
        ELSIF NEW.status = 'retired' AND OLD.status IN ('draft', 'approved') THEN
            IF src = 'desk' AND who_role <> 'official' THEN
                RAISE EXCEPTION 'only an official retires an answer';
            END IF;
            NEW.retired_by := who;
            NEW.retired_at := clock_timestamp();
            ev := 'retired';
        ELSE
            RAISE EXCEPTION 'an answer does not go from % to %', OLD.status, NEW.status;
        END IF;
    ELSE
        -- Nothing a reader sees changed (the embeddings, recomputed): no event.
        -- Who approved and on what basis are the trigger's alone.
        NEW.written_by := OLD.written_by;   NEW.written_at := OLD.written_at;
        NEW.approved_by := OLD.approved_by; NEW.approved_at := OLD.approved_at;
        NEW.basis := OLD.basis;
        NEW.retired_by := OLD.retired_by;   NEW.retired_at := OLD.retired_at;
        RETURN NEW;
    END IF;

    INSERT INTO faq_event (faq_id, event, source, actor, question, wordings, answer, chunk_ids, status)
    VALUES (NEW.id, ev, src, who, NEW.question, NEW.wordings, NEW.answer, NEW.chunk_ids, NEW.status);
    RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS faq_change_event ON faq;
CREATE TRIGGER faq_change_event BEFORE INSERT OR UPDATE OR DELETE ON faq
    FOR EACH ROW EXECUTE FUNCTION log_faq_event();

-- ---------------------------------------------------------------- grants
-- Read both; write the text, its embeddings and the status, naming the
-- account. Not who or when, nor the basis: the trigger sets those.
GRANT SELECT ON faq, faq_event TO traffic_app;
GRANT INSERT (question, wordings, answer, chunk_ids, embeddings, changed_by) ON faq TO traffic_app;
GRANT UPDATE (question, wordings, answer, chunk_ids, embeddings, status, changed_by) ON faq TO traffic_app;
GRANT USAGE ON SEQUENCE faq_id_seq TO traffic_app;
GRANT EXECUTE ON FUNCTION faq_basis(text[]) TO traffic_app;

COMMIT;
