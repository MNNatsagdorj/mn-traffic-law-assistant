-- Migration 006: review history.
--
-- Apply AFTER 005_reviewers.sql:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 006_review_history.sql
--
-- penalty / deadline hold only the current decision, and undo clears it, so
-- "who approved this, and did anyone take it back?" had no answer. Every
-- change to a row's review state now appends one row to review_event, written
-- by a trigger rather than by the desk, so a change that bypasses the desk is
-- recorded too:
--
--   source  desk   the review desk. actor = the signed-in reviewer, passed in
--                  the same UPDATE through penalty/deadline.review_actor
--                  (consumed by the trigger, never stored).
--           load   embed_load.py (it sets review.source = 'embed_load').
--                  A reload deletes and re-inserts rows, so a decision shows
--                  up as 'removed' from the old row and 'carried_over' to the
--                  new one; a 'removed' with no matching 'carried_over' is a
--                  decision the re-parse dropped because the claim changed.
--           db     anything else, e.g. a hand-written UPDATE. actor = the
--                  database login. The README forbids hand-editing
--                  verified_by; this is how you would find out it happened.
--
-- Events: qa_pass, approve, reject, undo_qa_pass, undo_approve, undo_reject,
-- edit (review columns changed without a state change), claim_edited (the
-- amount/duration/... of a row with a decision changed), removed,
-- carried_over.
--
-- Row ids are not stable across reloads, so every event carries the claim
-- itself (the row minus its review columns) and the article text it was
-- judged against. Query by provision, not by id:
--
--   SELECT at, event, source, actor_name, value, reason
--   FROM review_history
--   WHERE law_id = 'zorchil' AND article = '14.7' AND part = '5.3'
--   ORDER BY at, id;
--
-- Append-only: UPDATE, DELETE and TRUNCATE on review_event raise. The
-- application connects as the table's owner, who can still drop the trigger;
-- if the history must hold against the application's own database account,
-- give the backend a role without ownership.

CREATE TABLE review_event (
    id          BIGSERIAL PRIMARY KEY,
    at          TIMESTAMPTZ NOT NULL DEFAULT now(),   -- same clock as qa_at / verified_at
    kind        TEXT NOT NULL CHECK (kind IN ('penalty', 'deadline')),
    row_id      BIGINT NOT NULL,                      -- id at the time; not stable across reloads
    event       TEXT NOT NULL CHECK (event IN (
                    'qa_pass', 'approve', 'reject',
                    'undo_qa_pass', 'undo_approve', 'undo_reject',
                    'edit', 'claim_edited', 'removed', 'carried_over')),
    source      TEXT NOT NULL CHECK (source IN ('desk', 'load', 'db')),
    actor       TEXT NOT NULL,          -- reviewer.username for 'desk', else see above
    reason      TEXT,                   -- reject_reason, on 'reject'
    claim       JSONB NOT NULL,         -- the row without its review columns
    decision    JSONB NOT NULL,         -- review columns after the event ('removed': before)
    source_text TEXT                    -- chunk.text at the time; NULL if the chunk was gone
);

CREATE INDEX review_event_provision ON review_event (kind, (claim->>'chunk_id'), (claim->>'part'), at);
CREATE INDEX review_event_row       ON review_event (kind, row_id, at);
CREATE INDEX review_event_actor     ON review_event (actor, at);

CREATE FUNCTION review_event_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'review_event is append-only';
END $$;

CREATE TRIGGER review_event_no_change BEFORE UPDATE OR DELETE ON review_event
    FOR EACH ROW EXECUTE FUNCTION review_event_append_only();
CREATE TRIGGER review_event_no_truncate BEFORE TRUNCATE ON review_event
    FOR EACH STATEMENT EXECUTE FUNCTION review_event_append_only();

-- Written by the desk in the same UPDATE as the decision; the trigger reads it
-- and sets it back to NULL before the row is stored.
ALTER TABLE penalty  ADD COLUMN review_actor TEXT;
ALTER TABLE deadline ADD COLUMN review_actor TEXT;
COMMENT ON COLUMN penalty.review_actor IS
    'Write-only: the desk sets it in a decision''s UPDATE; log_review_event() records and clears it.';
COMMENT ON COLUMN deadline.review_actor IS
    'Write-only: the desk sets it in a decision''s UPDATE; log_review_event() records and clears it.';

CREATE FUNCTION log_review_event() RETURNS trigger LANGUAGE plpgsql AS $$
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
    ELSIF current_setting('review.source', true) = 'embed_load' THEN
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

CREATE TRIGGER penalty_review_event BEFORE INSERT OR UPDATE OR DELETE ON penalty
    FOR EACH ROW EXECUTE FUNCTION log_review_event();
CREATE TRIGGER deadline_review_event BEFORE INSERT OR UPDATE OR DELETE ON deadline
    FOR EACH ROW EXECUTE FUNCTION log_review_event();

CREATE VIEW review_history AS
    SELECT e.id, e.at, e.kind, e.row_id, e.event, e.source, e.actor,
           COALESCE(rv.display_name, e.actor) AS actor_name,
           e.claim->>'law_id'  AS law_id,
           e.claim->>'article' AS article,
           e.claim->>'part'    AS part,
           CASE e.kind
               WHEN 'penalty'  THEN (e.claim->>'unit_count') || ' нэгж · ' || (e.claim->>'subject')
               ELSE (e.claim->>'duration_value') || ' ' || (e.claim->>'duration_unit')
                    || CASE WHEN e.claim->>'day_basis' = 'working' THEN ' (ажлын)' ELSE '' END
                    || ' · ' || (e.claim->>'kind')
           END AS value,
           e.reason
    FROM review_event e
    LEFT JOIN reviewer rv ON rv.username = e.actor;
