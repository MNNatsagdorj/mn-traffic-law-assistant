-- Migration 008: accounts managed from the admin site, the super-admin, an
-- encrypted question log, and a record of every time a question is read.
--
-- Apply AFTER 007_app_role.sql, as the owner:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 008_admin.sql
-- Safe to re-run. Re-running 007 resets the backend role's grants to 007's
-- list, so re-run this file after it.
--
-- Accounts. A super-admin manages the desk's qa and official accounts from
-- the admin site: create, rename, change role, reset a password, disable.
-- Every account may change its own password. Each change is appended to
-- account_event by a trigger, under the account that made it (the backend
-- names it in reviewer.changed_by, as it names a reviewer in review_actor).
--
-- Super-admins read citizens' questions, so who is one is decided in psql,
-- not in the admin site: the backend's role (traffic_app) cannot create a
-- super-admin, make an account one, or change one, except a super-admin
-- changing their own password. Create one as the owner:
--
--   \prompt 'password: ' pw
--   INSERT INTO reviewer (username, display_name, role, password_hash)
--   VALUES ('boldoo', 'Болдбаатар Г.', 'superadmin', crypt(:'pw', gen_salt('bf', 10)));
--
-- A super-admin does not review: one role per account, as in 005.
--
-- The question log. qa_log (init.sql) was never written. The backend now
-- writes the question and the answer encrypted (AES-256-GCM, key in the
-- backend's environment, APP_PII_KEY), and in the clear only what holds no
-- personal data: which chunks were retrieved and cited, the model, whether
-- the answer was grounded, how long it took. The answer is encrypted too: its
-- situation summary restates the question.
--
-- traffic_app cannot SELECT the encrypted columns. The one way to them is
-- reveal_question(actor, id, reason), which checks that the actor is an
-- active super-admin, appends who, when and why to pii_access, and only then
-- returns the ciphertext. So a reading without a recorded reason needs the
-- owner's login, not a bug in the backend. pii_access and account_event are
-- append-only, like review_event.
--
-- Retention: purge_qa_log() deletes questions older than
-- config.qa_log_retention_days (365); the backend calls it daily. The
-- pii_access record outlives the question it was about.

BEGIN;

CREATE OR REPLACE FUNCTION append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

-- ---------------------------------------------------------------- accounts

ALTER TABLE reviewer DROP CONSTRAINT IF EXISTS reviewer_role_check;
ALTER TABLE reviewer ADD CONSTRAINT reviewer_role_check
    CHECK (role IN ('qa', 'official', 'superadmin'));
ALTER TABLE reviewer ADD COLUMN IF NOT EXISTS changed_by TEXT;
COMMENT ON COLUMN reviewer.changed_by IS
    'Set by the backend on every change: the account making it. Moved into account_event and cleared by the trigger.';

CREATE TABLE IF NOT EXISTS account_event (
    id        BIGSERIAL PRIMARY KEY,
    at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    username  TEXT NOT NULL,
    event     TEXT NOT NULL CHECK (event IN ('created', 'renamed', 'role_changed',
                                             'password_changed', 'disabled', 'enabled',
                                             'deleted')),
    source    TEXT NOT NULL CHECK (source IN ('admin', 'db')),
    actor     TEXT NOT NULL,
    detail    JSONB NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS account_event_user ON account_event (username, at DESC);

DROP TRIGGER IF EXISTS account_event_no_change ON account_event;
CREATE TRIGGER account_event_no_change BEFORE UPDATE OR DELETE ON account_event
    FOR EACH ROW EXECUTE FUNCTION append_only();
DROP TRIGGER IF EXISTS account_event_no_truncate ON account_event;
CREATE TRIGGER account_event_no_truncate BEFORE TRUNCATE ON account_event
    FOR EACH STATEMENT EXECUTE FUNCTION append_only();

CREATE OR REPLACE FUNCTION log_account_event() RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    app        CONSTANT boolean := session_user = 'traffic_app';
    who        text;
    who_role   text;
    src        text;
    self       boolean := false;
    pw_only    boolean;
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF app THEN
            RAISE EXCEPTION 'accounts are disabled, not deleted';
        END IF;
        INSERT INTO account_event (username, event, source, actor, detail)
        VALUES (OLD.username, 'deleted', 'db', session_user, jsonb_build_object('role', OLD.role));
        RETURN OLD;
    END IF;

    who := NEW.changed_by;
    NEW.changed_by := NULL;

    IF who IS NOT NULL THEN
        SELECT role INTO who_role FROM reviewer WHERE username = who AND disabled_at IS NULL;
        IF who_role IS NULL THEN
            RAISE EXCEPTION 'changed_by % is not an active account', who;
        END IF;
        self := TG_OP = 'UPDATE' AND who = OLD.username;
        IF who_role <> 'superadmin' AND NOT self THEN
            RAISE EXCEPTION '% may not change other accounts', who;
        END IF;
        src := 'admin';
    ELSIF app THEN
        RAISE EXCEPTION 'the backend must name the account making the change (changed_by)';
    ELSE
        src := 'db';
        who := session_user;
    END IF;

    IF app THEN
        pw_only := TG_OP = 'UPDATE'
            AND (to_jsonb(NEW) - 'password_hash' - 'changed_by')
              = (to_jsonb(OLD) - 'password_hash' - 'changed_by');
        -- One's own account: the password only.
        IF self AND NOT pw_only THEN
            RAISE EXCEPTION 'an account may change only its own password';
        END IF;
        -- Who reads questions is decided by the owner, in psql.
        IF NEW.role = 'superadmin' AND (TG_OP = 'INSERT' OR OLD.role <> 'superadmin') THEN
            RAISE EXCEPTION 'super-admin accounts are made by the owner in psql';
        END IF;
        IF TG_OP = 'UPDATE' AND OLD.role = 'superadmin' AND NOT (self AND pw_only) THEN
            RAISE EXCEPTION 'a super-admin account is changed by the owner in psql';
        END IF;
    END IF;

    IF TG_OP = 'INSERT' THEN
        INSERT INTO account_event (username, event, source, actor, detail)
        VALUES (NEW.username, 'created', src, who,
                jsonb_build_object('role', NEW.role, 'display_name', NEW.display_name));
        RETURN NEW;
    END IF;

    IF NEW.display_name IS DISTINCT FROM OLD.display_name THEN
        INSERT INTO account_event (username, event, source, actor, detail)
        VALUES (NEW.username, 'renamed', src, who,
                jsonb_build_object('from', OLD.display_name, 'to', NEW.display_name));
    END IF;
    IF NEW.role IS DISTINCT FROM OLD.role THEN
        INSERT INTO account_event (username, event, source, actor, detail)
        VALUES (NEW.username, 'role_changed', src, who,
                jsonb_build_object('from', OLD.role, 'to', NEW.role));
    END IF;
    IF NEW.password_hash IS DISTINCT FROM OLD.password_hash THEN
        INSERT INTO account_event (username, event, source, actor)
        VALUES (NEW.username, 'password_changed', src, who);
    END IF;
    IF OLD.disabled_at IS NULL AND NEW.disabled_at IS NOT NULL THEN
        INSERT INTO account_event (username, event, source, actor)
        VALUES (NEW.username, 'disabled', src, who);
    ELSIF OLD.disabled_at IS NOT NULL AND NEW.disabled_at IS NULL THEN
        INSERT INTO account_event (username, event, source, actor)
        VALUES (NEW.username, 'enabled', src, who);
    END IF;
    RETURN NEW;
END $$;

DROP TRIGGER IF EXISTS reviewer_account_event ON reviewer;
CREATE TRIGGER reviewer_account_event BEFORE INSERT OR UPDATE OR DELETE ON reviewer
    FOR EACH ROW EXECUTE FUNCTION log_account_event();

-- ---------------------------------------------------------------- question log

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_schema = 'public' AND table_name = 'qa_log' AND column_name = 'question') THEN
        IF EXISTS (SELECT 1 FROM qa_log) THEN
            RAISE EXCEPTION 'qa_log has rows in the old, unencrypted shape; 008 assumes it was never written';
        END IF;
        ALTER TABLE qa_log DROP COLUMN question, DROP COLUMN rewritten_query, DROP COLUMN answer;
        ALTER TABLE qa_log ALTER COLUMN session_id DROP NOT NULL;
        ALTER TABLE qa_log
            ADD COLUMN question_enc BYTEA NOT NULL,
            ADD COLUMN answer_enc   BYTEA NOT NULL,
            ADD COLUMN key_id       TEXT  NOT NULL,
            ADD COLUMN client_hash  TEXT,
            ADD COLUMN confidence   TEXT;
    END IF;
END $$;

COMMENT ON COLUMN qa_log.question_enc IS 'AES-256-GCM: version byte, 12-byte nonce, ciphertext and tag. Read only through reveal_question().';
COMMENT ON COLUMN qa_log.answer_enc IS 'The answer JSON, encrypted as question_enc: its summary restates the question.';
COMMENT ON COLUMN qa_log.key_id IS 'Which APP_PII_KEY encrypted the row.';
COMMENT ON COLUMN qa_log.client_hash IS 'Keyed hash of the client address: repeated sources, not who. Not readable by the backend role.';

INSERT INTO config (key, value, valid_from, note)
VALUES ('qa_log_retention_days', '365', '2026-12-22',
        'Questions older than this are deleted daily (008_admin.sql, purge_qa_log).')
ON CONFLICT DO NOTHING;

CREATE OR REPLACE FUNCTION purge_qa_log() RETURNS integer
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    days int;
    n int;
BEGIN
    SELECT value::int INTO days FROM config
    WHERE key = 'qa_log_retention_days' AND valid_from <= current_date
    ORDER BY valid_from DESC LIMIT 1;
    IF days IS NULL OR days < 1 THEN
        RAISE EXCEPTION 'config qa_log_retention_days is not set';
    END IF;
    DELETE FROM qa_log WHERE asked_at < now() - make_interval(days => days);
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END $$;

CREATE TABLE IF NOT EXISTS pii_access (
    id         BIGSERIAL PRIMARY KEY,
    at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    actor      TEXT NOT NULL,
    qa_log_id  BIGINT NOT NULL,     -- no FK: the record outlives the purged question
    reason     TEXT NOT NULL CHECK (char_length(btrim(reason)) BETWEEN 10 AND 1000)
);
CREATE INDEX IF NOT EXISTS pii_access_time ON pii_access (at DESC);

DROP TRIGGER IF EXISTS pii_access_no_change ON pii_access;
CREATE TRIGGER pii_access_no_change BEFORE UPDATE OR DELETE ON pii_access
    FOR EACH ROW EXECUTE FUNCTION append_only();
DROP TRIGGER IF EXISTS pii_access_no_truncate ON pii_access;
CREATE TRIGGER pii_access_no_truncate BEFORE TRUNCATE ON pii_access
    FOR EACH STATEMENT EXECUTE FUNCTION append_only();

CREATE OR REPLACE FUNCTION reveal_question(p_actor text, p_id bigint, p_reason text)
RETURNS TABLE (question_enc bytea, answer_enc bytea, key_id text, access_id bigint)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
#variable_conflict use_column
DECLARE
    aid bigint;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM reviewer r
                   WHERE r.username = p_actor AND r.role = 'superadmin' AND r.disabled_at IS NULL) THEN
        RAISE EXCEPTION '% is not an active super-admin', p_actor USING ERRCODE = 'insufficient_privilege';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM qa_log q WHERE q.id = p_id) THEN
        RAISE EXCEPTION 'qa_log % does not exist', p_id USING ERRCODE = 'no_data_found';
    END IF;
    INSERT INTO pii_access (actor, qa_log_id, reason)
    VALUES (p_actor, p_id, btrim(p_reason))
    RETURNING id INTO aid;
    RETURN QUERY SELECT q.question_enc, q.answer_enc, q.key_id, aid FROM qa_log q WHERE q.id = p_id;
END $$;

-- ---------------------------------------------------------------- grants

-- qa_log: the clear columns to read, every column to write, none of the
-- encrypted ones (or the client hash) to read.
REVOKE ALL ON qa_log FROM traffic_app;
GRANT SELECT (id, session_id, asked_at, retrieved_ids, cited_ids, model, grounded, refused,
              latency_ms, feedback, key_id, confidence)
    ON qa_log TO traffic_app;
GRANT INSERT (session_id, retrieved_ids, cited_ids, model, grounded, refused, latency_ms,
              question_enc, answer_enc, key_id, client_hash, confidence)
    ON qa_log TO traffic_app;
GRANT USAGE ON SEQUENCE qa_log_id_seq TO traffic_app;

GRANT SELECT ON account_event, pii_access TO traffic_app;

-- Accounts: no DELETE (disable instead); the trigger above limits the rest.
GRANT INSERT (username, display_name, role, password_hash, changed_by) ON reviewer TO traffic_app;
GRANT UPDATE (display_name, role, password_hash, disabled_at, changed_by) ON reviewer TO traffic_app;

REVOKE ALL ON FUNCTION purge_qa_log() FROM PUBLIC;
REVOKE ALL ON FUNCTION reveal_question(text, bigint, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION purge_qa_log() TO traffic_app;
GRANT EXECUTE ON FUNCTION reveal_question(text, bigint, text) TO traffic_app;

COMMIT;
