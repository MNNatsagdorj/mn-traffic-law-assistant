"""
Load corpus.jsonl into Postgres: embed via TEI, insert chunks, parse penalties
and deadlines.

    docker compose up -d db tei
    python embed_load.py --corpus corpus.jsonl
    python embed_load.py --corpus corpus.jsonl --skip-embed   # re-parse only
    python embed_load.py --corpus corpus.jsonl --embed-changed  # after a re-fetch

Requires init.sql, 002_deadlines.sql, 003_review.sql and 004_sanctions.sql to
have been applied. Run this offline. The Spring Boot app only ever reads.
Re-running is safe: chunks upsert on chunk_id, and penalty/deadline rows for a
chunk are replaced; review decisions are carried over to a re-parsed row only
when it says the same thing (see PEN_KEY / DL_KEY).
"""

import argparse
import json
import os
import sys
import pathlib

import psycopg
import requests

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from penalties import extract_penalties  # noqa: E402
from deadlines import extract_deadlines  # noqa: E402
from ingest_legalinfo import PART_RE  # noqa: E402


def penalties_by_part(rec, top_level_only=False):
    """Yield (part, part_text) with the part each fine or deadline belongs to.

    A sub-chunk of a long article holds several parts (14.7:p1 covers parts
    1–6). Attributing every fine in it to the chunk's first part makes
    calculatePenalty return the range over the whole chunk, which is useless.
    Split the text on part boundaries and parse each part on its own.

    Fines sit in the item that names them ("3.2. ... торгоно"), so penalties
    split at every depth. Deadlines are different: "гомдлыг дараах хугацаанд
    гаргана: 2.1. ... 5 өдрийн дотор; 2.2. ..." puts the verb in the list head
    and the windows in the items, so the deadline parser needs the whole хэсэг
    (top_level_only=True) or it never sees what the window is for."""
    text = rec["text"]
    if rec.get("heading_path") and text.startswith(rec["heading_path"]):
        text = text[len(rec["heading_path"]):]
    matches = [m for m in PART_RE.finditer(text)
               if not (top_level_only and "." in m.group(1))]
    starts = [m.start() for m in matches]
    if not starts:
        yield rec.get("part"), text
        return
    if starts[0] > 0 and text[:starts[0]].strip():
        yield rec.get("part"), text[:starts[0]]
    for m, a, b in zip(matches, starts, starts[1:] + [len(text)]):
        yield m.group(1), text[a:b]

# Review decisions (003_review.sql) must survive a reload: a re-parse deletes
# and re-inserts every penalty/deadline row for a chunk, and the official's
# sign-off is the scarcest thing in the project. Rows are matched on their
# natural key before deletion and the decision columns copied onto the new
# row. Only columns that exist are touched, so this also works before 003.
REVIEW_COLS = ["verified_by", "verified_at", "qa_by", "qa_at",
               "rejected_by", "rejected_at", "reject_reason"]
# The sanctions are part of the key: a row whose licence term or detention
# changed on re-parse is a different claim, and an earlier sign-off did not
# cover it.
PEN_KEY = ("part", "subject::text", "unit_count", "licence_deprived",
           "licence_months_min", "licence_months_max",
           "detention_days_min", "detention_days_max")
DL_KEY = ("part", "kind::text", "duration_value", "duration_unit", "day_basis::text")


def require_migration_004(cur):
    cur.execute("SELECT 1 FROM information_schema.columns "
                "WHERE table_name='penalty' AND column_name='licence_deprived'")
    if cur.fetchone() is None:
        sys.exit("penalty.licence_deprived is missing: apply 004_sanctions.sql "
                 "(after 002 and 003) before loading.")


def review_columns(cur, table):
    cur.execute("SELECT column_name FROM information_schema.columns "
                "WHERE table_name=%s", (table,))
    have = {c for (c,) in cur.fetchall()}
    return [c for c in REVIEW_COLS if c in have]


def snapshot(cur, table, chunk_id, key, cols):
    if not cols:
        return {}
    cur.execute(f"SELECT {', '.join(key)}, {', '.join(cols)} FROM {table} "
                f"WHERE chunk_id=%s", (chunk_id,))
    k = len(key)
    return {tuple(row[:k]): row[k:] for row in cur.fetchall()
            if any(v is not None for v in row[k:])}


def restore(cur, table, row_id, saved, cols):
    if not saved:
        return 0
    cur.execute(f"UPDATE {table} SET {', '.join(c + '=%s' for c in cols)} "
                f"WHERE id=%s", (*saved, row_id))
    return 1


# The owner, not the backend's traffic_app (007_app_role.sql): a load deletes
# and re-inserts rows, which that role cannot, and only a login that can is
# recorded in review_event as the loader.
def dsn():
    """PG_DSN, else the owner on this host with DB_PASSWORD. No default
    password: the database is created with DB_PASSWORD (docker-compose.yml)."""
    if os.getenv("PG_DSN"):
        return os.environ["PG_DSN"]
    if not os.getenv("DB_PASSWORD"):
        sys.exit("Set PG_DSN, or DB_PASSWORD for the owner on this host "
                 "(postgresql://traffic:...@localhost:5432/traffic).")
    from urllib.parse import quote
    return ("postgresql://traffic:%s@localhost:5432/traffic"
            % quote(os.environ["DB_PASSWORD"], safe=""))


TEI = os.getenv("EMBEDDING_BASE_URL", "http://localhost:8081")
DIM = int(os.getenv("EMBEDDING_DIM", "1024"))


def embed(texts, batch=16):
    out = []
    for i in range(0, len(texts), batch):
        r = requests.post(f"{TEI}/embed",
                          json={"inputs": texts[i:i + batch], "normalize": True},
                          timeout=180)
        r.raise_for_status()
        out.extend(r.json())
        print(f"  embedded {min(i + batch, len(texts))}/{len(texts)}", end="\r")
    print()
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus", required=True)
    ap.add_argument("--skip-embed", action="store_true",
                    help="load text, penalties and deadlines only; keep existing vectors")
    ap.add_argument("--embed-missing", action="store_true",
                    help="embed only chunks that have no vector in the DB yet "
                         "(after a splitter fix that changed a few chunk ids)")
    ap.add_argument("--embed-changed", action="store_true",
                    help="embed chunks that are new, have no vector, or whose heading "
                         "or text differs from the DB (after a re-fetch). "
                         "--embed-missing would keep the OLD vector of a chunk whose "
                         "text changed under the same id")
    args = ap.parse_args()

    rows = [json.loads(l) for l in open(args.corpus, encoding="utf-8") if l.strip()]
    print(f"{len(rows)} chunks")

    vectors = [None] * len(rows)
    todo = [] if args.skip_embed else list(range(len(rows)))
    if args.embed_missing or args.embed_changed:
        with psycopg.connect(dsn()) as conn:
            have = {cid: (hp or "", txt) for (cid, hp, txt) in conn.execute(
                "SELECT chunk_id, heading_path, text FROM chunk WHERE embedding IS NOT NULL")}
        if args.embed_changed:
            # What gets embedded is heading_path + text (below), so a change to
            # either needs a new vector.
            todo = [i for i, r in enumerate(rows)
                    if (r.get("heading_path") or "", r["text"]) != have.get(r["chunk_id"])]
            print(f"{len(todo)} chunks new or changed")
        else:
            todo = [i for i in range(len(rows)) if rows[i]["chunk_id"] not in have]
            print(f"{len(todo)} chunks without a vector")
    if todo:
        # Embed heading_path + text together. The article number lives in the
        # heading and is often the only thing separating two similar provisions.
        payload = [f"{rows[i].get('heading_path','')}\n{rows[i]['text']}" for i in todo]
        vecs = embed(payload)
        if vecs and len(vecs[0]) != DIM:
            sys.exit(f"model returns dim {len(vecs[0])}, schema expects {DIM}. "
                     f"Fix vector(N) in init.sql and recreate the table.")
        for i, v in zip(todo, vecs):
            vectors[i] = v

    with psycopg.connect(dsn()) as conn, conn.cursor() as cur:
        require_migration_004(cur)
        # The whole load is one transaction. With 006_review_history.sql the
        # review_event trigger reads this and records deleted and carried-over
        # decisions as source 'load', not as hand edits. Harmless without 006.
        cur.execute("SELECT set_config('review.source', 'embed_load', true)")
        laws = {}
        for r in rows:
            laws.setdefault(r["law"], (r.get("law_name", r["law"]),
                                       r.get("source_url", "")))
        for lid, (name, url) in laws.items():
            cur.execute(
                "INSERT INTO law (id, name_mn, source_url) VALUES (%s,%s,%s) "
                "ON CONFLICT (id) DO UPDATE SET name_mn=EXCLUDED.name_mn, "
                "source_url=EXCLUDED.source_url, fetched_at=now()",
                (lid, name, url))

        pen_cols = review_columns(cur, "penalty")
        dl_cols = review_columns(cur, "deadline")
        n_pen = n_dl = n_kept = 0
        for r, vec in zip(rows, vectors):
            cur.execute("""
                INSERT INTO chunk (chunk_id, law_id, article, part, heading,
                                   heading_path, text, amendment_notes,
                                   last_amended_year, embedding)
                VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,CAST(%s AS vector))
                ON CONFLICT (chunk_id) DO UPDATE SET
                    part=EXCLUDED.part, heading=EXCLUDED.heading,
                    heading_path=EXCLUDED.heading_path,
                    text=EXCLUDED.text,
                    -- --skip-embed must not wipe vectors already loaded
                    embedding=COALESCE(EXCLUDED.embedding, chunk.embedding),
                    amendment_notes=EXCLUDED.amendment_notes,
                    last_amended_year=EXCLUDED.last_amended_year
            """, (r["chunk_id"], r["law"], r["article"], r.get("part"),
                  r.get("heading"), r.get("heading_path"), r["text"],
                  json.dumps(r.get("amendment_notes", []), ensure_ascii=False),
                  r.get("last_amended_year"),
                  # pgvector's text form is '[x,y,...]', which is what str(list)
                  # produces. The explicit CAST keeps this independent of how
                  # psycopg types a bare string parameter.
                  str(vec) if vec is not None else None))

            saved_pen = snapshot(cur, "penalty", r["chunk_id"], PEN_KEY, pen_cols)
            saved_dl = snapshot(cur, "deadline", r["chunk_id"], DL_KEY, dl_cols)
            cur.execute("DELETE FROM penalty WHERE chunk_id=%s", (r["chunk_id"],))
            cur.execute("DELETE FROM deadline WHERE chunk_id=%s", (r["chunk_id"],))
            for part, part_text in penalties_by_part(r):
                for p in extract_penalties(part_text):
                    cur.execute("""
                        INSERT INTO penalty (chunk_id, law_id, article, part,
                                             subject, unit_count,
                                             licence_deprived, licence_months_min,
                                             licence_months_max, detention_days_min,
                                             detention_days_max, raw_excerpt)
                        VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) RETURNING id
                    """, (r["chunk_id"], r["law"], r["article"], part,
                          p["subject"], p["unit_count"],
                          p["licence_deprived"], p["licence_months_min"],
                          p["licence_months_max"], p["detention_days_min"],
                          p["detention_days_max"], p["raw"]))
                    new_id = cur.fetchone()[0]
                    n_kept += restore(cur, "penalty", new_id,
                                      saved_pen.get((part, p["subject"], p["unit_count"],
                                                     p["licence_deprived"],
                                                     p["licence_months_min"],
                                                     p["licence_months_max"],
                                                     p["detention_days_min"],
                                                     p["detention_days_max"])),
                                      pen_cols)
                    n_pen += 1
            for part, part_text in penalties_by_part(r, top_level_only=True):
                for d in extract_deadlines(part_text):
                    cur.execute("""
                        INSERT INTO deadline (chunk_id, law_id, article, part, kind,
                                              duration_value, duration_unit,
                                              day_basis, trigger_event, raw_excerpt)
                        VALUES (%s,%s,%s,%s,CAST(%s AS deadline_kind),%s,%s,
                                CAST(%s AS day_basis),%s,%s) RETURNING id
                    """, (r["chunk_id"], r["law"], r["article"], part,
                          d["kind"], d["value"], d["unit"], d["day_basis"],
                          d["trigger"], d["raw"]))
                    new_id = cur.fetchone()[0]
                    n_kept += restore(cur, "deadline", new_id,
                                      saved_dl.get((part, d["kind"], d["value"],
                                                    d["unit"], d["day_basis"])),
                                      dl_cols)
                    n_dl += 1

        # Chunks that no longer exist in the corpus (a splitter fix merged or
        # renamed them) must not linger: they would still be retrievable.
        # penalty and deadline rows cascade.
        cur.execute("DELETE FROM chunk WHERE chunk_id <> ALL(%s)",
                    ([r["chunk_id"] for r in rows],))
        n_stale = cur.rowcount
        conn.commit()

    print(f"loaded {len(rows)} chunks, {n_pen} penalty rows, {n_dl} deadline rows, "
          f"{n_kept} review decisions carried over"
          + (f", removed {n_stale} stale chunks" if n_stale else ""))
    print("\nNEXT: the review desk (web-admin; README, Admin site). Do the developer "
          "QA pass yourself — signed in with a 'qa' account (005_reviewers.sql) — "
          "before the official sits down; with "
          "app.review.gate=true nothing is served until they sign a row off. "
          "Deadlines first: a wrong fine costs money the person can dispute, a "
          "wrong appeal window costs the right to dispute at all.\n"
          "  SELECT * FROM review_progress;")


if __name__ == "__main__":
    main()
