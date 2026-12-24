-- Migration 010: why an answer was refused, kept in the question log.
--
-- Apply AFTER 009_second_factor.sql, as the owner:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 010_refusal_reason.sql
-- Safe to re-run. Re-running 008 resets the backend role's grants on qa_log to
-- 008's list, so re-run this file after it.
--
-- Every refusal reached the citizen as the same card ("no legal basis was
-- found"), whatever the cause: an answer cut at the token limit, JSON that did
-- not parse, a citation no tool returned, a figure no tool returned. The
-- reason was written to the backend's log only, which a restart can lose.
-- AnswerValidator's reasons hold rule names, chunk ids and the figure that
-- failed ("400 нэгж"), never the question, so the column is not encrypted and
-- the backend's role may read it.

BEGIN;

ALTER TABLE qa_log ADD COLUMN IF NOT EXISTS refusal_reason TEXT;
COMMENT ON COLUMN qa_log.refusal_reason IS
    'Why the model''s answer was refused (AnswerValidator); null when it was served. Holds no question text.';

GRANT SELECT (refusal_reason) ON qa_log TO traffic_app;
GRANT INSERT (refusal_reason) ON qa_log TO traffic_app;

COMMIT;
