-- Migration 005: review desk accounts.
--
-- Apply AFTER 004_sanctions.sql:
--   docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 005_reviewers.sql
--
-- Until now the desk took the reviewer's name from a text box, so anyone who
-- could reach it could type any name and approve a row — and approval is what
-- lets calculatePenalty / getDeadlines serve it (app.review.gate=true). Each
-- reviewer now has an account with exactly one role:
--
--   qa        developer. Sees rows not yet QA'd; may qa_pass or reject them.
--   official  police official. Sees QA'd rows; may approve or reject them.
--
-- One role per account keeps the two stages with two people. The backend also
-- refuses an approval by the account that QA'd the same row.
--
-- Add a reviewer from psql, so the password stays out of shell history:
--
--   \prompt 'password: ' pw
--   INSERT INTO reviewer (username, display_name, role, password_hash)
--   VALUES ('bat', 'Бат-Эрдэнэ Д.', 'official', crypt(:'pw', gen_salt('bf', 10)));
--
-- Disable rather than delete, so the names on past decisions still resolve:
--   UPDATE reviewer SET disabled_at = now() WHERE username = 'bat';
--
-- The desk uses HTTP Basic: serve it over HTTPS only (reverse proxy), or the
-- password crosses the network in the clear on every request.

CREATE EXTENSION IF NOT EXISTS pgcrypto;   -- crypt()/gen_salt('bf') = bcrypt

CREATE TABLE reviewer (
    username      TEXT PRIMARY KEY CHECK (username ~ '^[a-z0-9._-]{2,40}$'),
    display_name  TEXT NOT NULL,
    role          TEXT NOT NULL CHECK (role IN ('qa', 'official')),
    password_hash TEXT NOT NULL CHECK (password_hash LIKE '$2%'),
    disabled_at   TIMESTAMPTZ,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON COLUMN penalty.qa_by IS 'reviewer.username of the developer who QA''d the row';
COMMENT ON COLUMN penalty.verified_by IS 'reviewer.username of the official who signed the row off';
COMMENT ON COLUMN deadline.qa_by IS 'reviewer.username of the developer who QA''d the row';
COMMENT ON COLUMN deadline.verified_by IS 'reviewer.username of the official who signed the row off';
