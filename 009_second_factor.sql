-- Migration 009: a second sign-in factor for every staff account: a
-- six-digit code from an authenticator app (TOTP, RFC 6238: HMAC-SHA1, 30-second
-- steps), after the password.
--
-- Apply AFTER 008_admin.sql, as the owner:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 009_second_factor.sql
-- Safe to re-run. Re-running 007 resets the backend role's grants to 007's
-- list, so re-run 008 and this file after it.
--
-- An account without a row here sets one up at its next sign-in: after the
-- password the admin site shows a new secret (as a QR code and as text), and
-- the first code from it both proves the app has it and stores it. With a
-- row, sign-in asks for a code. A code is good for one sign-in: last_step is
-- the newest 30-second step used, and an older or equal one is refused.
--
-- A super-admin resets another account's factor from the admin site (lost
-- phone): the row is deleted, the account's sessions end, and the account sets
-- a new one up at its next sign-in. A super-admin's own factor, like the rest
-- of a super-admin account, is reset by the owner in psql:
--   DELETE FROM staff_totp WHERE username = 'boldoo';
--
-- The backend's role (traffic_app) reads the secrets (it checks the codes) and
-- moves last_step forward, and nothing else: setting a factor up and resetting
-- one go through the two functions below, which check who may do it and
-- record it in account_event. A secret is stored as base32 text, like the
-- password hash next to it: either alone does not sign in.

BEGIN;

CREATE TABLE IF NOT EXISTS staff_totp (
    username    TEXT PRIMARY KEY REFERENCES reviewer (username) ON DELETE CASCADE,
    secret      TEXT NOT NULL CHECK (secret ~ '^[A-Z2-7]{32}$'),
    enabled_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_step   BIGINT NOT NULL DEFAULT 0 CHECK (last_step >= 0)
);
COMMENT ON TABLE staff_totp IS 'Second sign-in factor per staff account (009_second_factor.sql).';
COMMENT ON COLUMN staff_totp.secret IS '20 random bytes, base32 without padding.';
COMMENT ON COLUMN staff_totp.enabled_at IS 'A session signed in before this ends (the backend compares the two).';
COMMENT ON COLUMN staff_totp.last_step IS 'The newest 30-second step a code was used for: a code is good once.';

ALTER TABLE account_event DROP CONSTRAINT IF EXISTS account_event_event_check;
ALTER TABLE account_event ADD CONSTRAINT account_event_event_check
    CHECK (event IN ('created', 'renamed', 'role_changed', 'password_changed', 'disabled', 'enabled',
                     'deleted', 'second_factor_set', 'second_factor_reset'));

-- Every row added or removed is recorded, under the account the function
-- names, or under the DB role for a change made in psql.
CREATE OR REPLACE FUNCTION log_second_factor_event() RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    who  text := nullif(current_setting('app.second_factor_actor', true), '');
    src  text := 'admin';
BEGIN
    IF who IS NULL THEN
        src := 'db';
        who := session_user;
    END IF;
    IF TG_OP = 'INSERT' THEN
        INSERT INTO account_event (username, event, source, actor)
        VALUES (NEW.username, 'second_factor_set', src, who);
        RETURN NEW;
    END IF;
    INSERT INTO account_event (username, event, source, actor)
    VALUES (OLD.username, 'second_factor_reset', src, who);
    RETURN OLD;
END $$;

DROP TRIGGER IF EXISTS staff_totp_event ON staff_totp;
CREATE TRIGGER staff_totp_event AFTER INSERT OR DELETE ON staff_totp
    FOR EACH ROW EXECUTE FUNCTION log_second_factor_event();

-- An active account stores its first factor, with the step of the code that
-- proved it, so that code cannot be used again. Refused when the account
-- already has one: a factor is replaced only by a reset.
CREATE OR REPLACE FUNCTION enroll_second_factor(p_username text, p_secret text, p_step bigint)
RETURNS timestamptz
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    since timestamptz;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM reviewer WHERE username = p_username AND disabled_at IS NULL) THEN
        RAISE EXCEPTION '% is not an active account', p_username USING ERRCODE = 'insufficient_privilege';
    END IF;
    PERFORM set_config('app.second_factor_actor', p_username, true);
    INSERT INTO staff_totp (username, secret, last_step)
    VALUES (p_username, p_secret, p_step)
    ON CONFLICT (username) DO NOTHING
    RETURNING enabled_at INTO since;
    PERFORM set_config('app.second_factor_actor', '', true);
    IF since IS NULL THEN
        RAISE EXCEPTION '% already has a second factor', p_username USING ERRCODE = 'unique_violation';
    END IF;
    RETURN since;
END $$;

-- An active super-admin removes another account's factor. A super-admin's
-- own is reset in psql. Returns false when the account had none.
CREATE OR REPLACE FUNCTION reset_second_factor(p_actor text, p_username text)
RETURNS boolean
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    removed boolean;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM reviewer
                   WHERE username = p_actor AND role = 'superadmin' AND disabled_at IS NULL) THEN
        RAISE EXCEPTION '% is not an active super-admin', p_actor USING ERRCODE = 'insufficient_privilege';
    END IF;
    IF EXISTS (SELECT 1 FROM reviewer WHERE username = p_username AND role = 'superadmin') THEN
        RAISE EXCEPTION 'a super-admin''s second factor is reset by the owner in psql'
            USING ERRCODE = 'insufficient_privilege';
    END IF;
    PERFORM set_config('app.second_factor_actor', p_actor, true);
    DELETE FROM staff_totp WHERE username = p_username;
    removed := FOUND;
    PERFORM set_config('app.second_factor_actor', '', true);
    RETURN removed;
END $$;

-- ---------------------------------------------------------------- grants

REVOKE ALL ON staff_totp FROM traffic_app;
GRANT SELECT (username, secret, enabled_at, last_step) ON staff_totp TO traffic_app;
GRANT UPDATE (last_step) ON staff_totp TO traffic_app;

REVOKE ALL ON FUNCTION enroll_second_factor(text, text, bigint) FROM PUBLIC;
REVOKE ALL ON FUNCTION reset_second_factor(text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION enroll_second_factor(text, text, bigint) TO traffic_app;
GRANT EXECUTE ON FUNCTION reset_second_factor(text, text) TO traffic_app;

COMMIT;
