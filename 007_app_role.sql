-- Migration 007: the backend's own database role.
--
-- Apply AFTER 006_review_history.sql, as the owner:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 007_app_role.sql
-- then give the role a password, once, at psql's prompt (\password hashes it
-- in psql, so the plain text is not sent, logged, or left in shell history):
--   docker exec -it police_chatbot-db-1 psql -U traffic -d traffic -c '\password traffic_app'
--
-- Until now the backend logged in as traffic: the owner of every table and, in
-- the compose image, a superuser. Whoever got the backend's credentials (its
-- environment, its host, a hole in it) could change any fine, sign rows off
-- without an account, or drop the trigger that keeps review_event
-- append-only. The backend now logs in as traffic_app, which can
--
--   read    what the chat and the review desk show (the grants below)
--   update  the review columns of penalty and deadline — the desk's
--           decisions — and nothing else: not an amount, not the law text,
--           not the unit rate in config
--
-- and cannot insert or delete anything, write review_event or reviewer, or
-- change the schema. review_event is written only by log_review_event(), which
-- now runs as its owner (SECURITY DEFINER), so the role can neither forge nor
-- erase history.
--
-- traffic stays the owner, and the login for migrations and embed_load.py
-- (which deletes and re-inserts rows). It is not a login for a running
-- service.
--
-- What traffic_app can still do, by design: decide as any active reviewer
-- (the backend is what checks a reviewer's password), and set the review
-- columns without naming one — recorded as source 'db' under traffic_app.
--
-- No default privileges: a table the backend starts reading needs a GRANT in
-- the migration that creates it, and a forgotten one fails loudly
-- (ToolsDbTest, ChatFlowDbTest and AppRoleDbTest run as this role) rather
-- than every new table being readable. The qa_log writer, when it exists,
-- needs INSERT on qa_log and USAGE on its id sequence.
--
-- Safe to re-run: the grants are reset to exactly this list.

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'traffic_app') THEN
        -- No password yet, so it cannot sign in until \password above.
        CREATE ROLE traffic_app LOGIN;
    END IF;
END $$;
ALTER ROLE traffic_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;

-- PostgreSQL 15+ already keeps ordinary roles from creating objects in
-- public; older servers do not.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO traffic_app;

REVOKE ALL ON ALL TABLES IN SCHEMA public FROM traffic_app;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM traffic_app;

-- Read. reviewer includes password_hash: the backend checks desk logins.
GRANT SELECT ON law, chunk, config, penalty, deadline, procedure, qa_log,
                reviewer, review_event,
                review_queue, review_progress, review_history
    TO traffic_app;

-- Write: the desk's decisions (003) and the reviewer it names (006).
GRANT UPDATE (qa_by, qa_at, verified_by, verified_at,
              rejected_by, rejected_at, reject_reason, review_actor)
    ON penalty, deadline TO traffic_app;

-- 006's trigger function, with two changes:
--   SECURITY DEFINER  it inserts into review_event as its owner, because
--                     traffic_app has no INSERT there. search_path is pinned,
--                     as for every SECURITY DEFINER function.
--   load source       'embed_load' in review.source is believed only from a
--                     login that can delete rows of the table, i.e. the
--                     loader. Any role can set a custom setting, and without
--                     this check traffic_app could record a sign-off of its
--                     own as a reload's 'carried_over'.
CREATE OR REPLACE FUNCTION log_review_event() RETURNS trigger
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    review_cols CONSTANT text[] := ARRAY['qa_by', 'qa_at', 'verified_by', 'verified_at',
                                         'rejected_by', 'rejected_at', 'reject_reason'];
    o jsonb := CASE WHEN TG_OP = 'INSERT' THEN '{}'::jsonb ELSE to_jsonb(OLD) END;
    n jsonb := CASE WHEN TG_OP = 'DELETE' THEN '{}'::jsonb ELSE to_jsonb(NEW) END;
    r jsonb;            -- the row the event is about
    who text;
    src text;
    evs text[] := '{}';
    changed boolean := false;
    c text;
    ev text;
    txt text;
BEGIN
    IF TG_OP <> 'DELETE' THEN
        who := NEW.review_actor;
        NEW.review_actor := NULL;
    END IF;
    r := CASE WHEN TG_OP = 'DELETE' THEN o ELSE n END;

    IF who IS NOT NULL THEN
        IF NOT EXISTS (SELECT 1 FROM reviewer WHERE username = who AND disabled_at IS NULL) THEN
            RAISE EXCEPTION 'review_actor % is not an active reviewer', who;
        END IF;
        src := 'desk';
    ELSIF current_setting('review.source', true) = 'embed_load'
          AND has_table_privilege(session_user, TG_RELID, 'DELETE') THEN
        src := 'load'; who := 'embed_load';
    ELSE
        src := 'db'; who := session_user;
    END IF;

    FOREACH c IN ARRAY review_cols LOOP
        IF (o ->> c) IS DISTINCT FROM (n ->> c) THEN changed := true; END IF;
    END LOOP;

    IF TG_OP = 'DELETE' THEN
        IF o->>'qa_at' IS NOT NULL OR o->>'verified_at' IS NOT NULL OR o->>'rejected_at' IS NOT NULL THEN
            evs := ARRAY['removed'];
        END IF;
    ELSIF changed AND src = 'load' THEN
        evs := ARRAY['carried_over'];
    ELSIF changed THEN
        IF o->>'qa_at' IS NULL AND n->>'qa_at' IS NOT NULL THEN evs := evs || 'qa_pass'::text;
        ELSIF o->>'qa_at' IS NOT NULL AND n->>'qa_at' IS NULL THEN evs := evs || 'undo_qa_pass'::text; END IF;
        IF o->>'verified_at' IS NULL AND n->>'verified_at' IS NOT NULL THEN evs := evs || 'approve'::text;
        ELSIF o->>'verified_at' IS NOT NULL AND n->>'verified_at' IS NULL THEN evs := evs || 'undo_approve'::text; END IF;
        IF o->>'rejected_at' IS NULL AND n->>'rejected_at' IS NOT NULL THEN evs := evs || 'reject'::text;
        ELSIF o->>'rejected_at' IS NOT NULL AND n->>'rejected_at' IS NULL THEN evs := evs || 'undo_reject'::text; END IF;
        IF cardinality(evs) = 0 THEN evs := ARRAY['edit']; END IF;
    ELSIF TG_OP = 'UPDATE'
          AND (o->>'qa_at' IS NOT NULL OR o->>'verified_at' IS NOT NULL OR o->>'rejected_at' IS NOT NULL)
          AND (o - review_cols - 'review_actor') IS DISTINCT FROM (n - review_cols - 'review_actor') THEN
        evs := ARRAY['claim_edited'];
    END IF;

    IF cardinality(evs) > 0 THEN
        SELECT ch.text INTO txt FROM chunk ch WHERE ch.chunk_id = r->>'chunk_id';
        FOREACH ev IN ARRAY evs LOOP
            INSERT INTO review_event (kind, row_id, event, source, actor, reason, claim, decision, source_text)
            VALUES (TG_TABLE_NAME, (r->>'id')::bigint, ev, src, who,
                    CASE WHEN ev = 'reject' THEN n->>'reject_reason' END,
                    r - review_cols - 'review_actor',
                    jsonb_strip_nulls(jsonb_build_object(
                        'qa_by', r->'qa_by', 'qa_at', r->'qa_at',
                        'verified_by', r->'verified_by', 'verified_at', r->'verified_at',
                        'rejected_by', r->'rejected_by', 'rejected_at', r->'rejected_at',
                        'reject_reason', r->'reject_reason')),
                    txt);
        END LOOP;
    END IF;

    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;
