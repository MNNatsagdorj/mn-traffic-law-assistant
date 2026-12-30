# Замын хөдөлгөөний хуулийн мэдээллийн туслах — scaffold

Self-hosted RAG assistant for Mongolian traffic law. Spring Boot 3 + Postgres/pgvector
+ TEI + vLLM. Nothing calls out to a third party at runtime.

Three institutional decisions shape the design and are recorded at the top of
`INSTITUTIONAL_QUESTIONS.md` (answered 2026-09-03): data stays in Mongolia, no
official police branding, and fine amounts are estimates rather than
human-verified figures. The product name above dropped "цагдаа" for decision 2;
the Java package `mn.police.assistant` is internal and was left alone.

The product is **advice, not a fine lookup**: it answers "this happened, what
do I do, what are my options, what clock is already running". The fine amount
is one field of that answer. See "Advice pivot" below for what that changed.

The Python ingest scripts, the SQL schema and migrations and the compose file
live in the repo root; the Spring Boot backend is a Maven project under
`backend/`. See "Layout" and "Backend status" below before assuming any other
directory exists.

---

## Part 1 — Testing the Phase 0 kit locally

**Requirements:** Python 3.11+ (3.14 works), ~10 GB disk if you run all four
embedding models, Docker. No GPU needed for the benchmark — it is slow on CPU
but it finishes.

```bash
python -m venv .venv && source .venv/bin/activate   # Windows: .venv\Scripts\activate
pip install -r requirements.txt
```

Everything except the fetcher runs offline with built-in self-tests, so verify
the parsers first:

```bash
python penalties.py          # 16 cases: amounts, subjects, licence deprivation, detention
python deadlines.py          # 14 cases: working days, "долоо хоног" = week, suspensions excluded
python ingest_legalinfo.py   # article + clause splitting, amendment stripping
```

Then build the corpus:

```bash
python fetch_legalinfo.py --out corpus.jsonl
```

Raw HTML is cached under `.cache/` for 7 days, so re-runs are free and offline.
The ten law IDs in `LAWS` have been checked with `verify_law_ids.py` (title
matches, consolidated text, not an amendment act). If you add a law:

```bash
python find_law_id.py "АВТОТЭЭВРИЙН ТУХАЙ"   # binary-searches legalinfo's title index
python verify_law_ids.py 29                  # prints the title the id resolves to
```

legalinfo.mn hosts consolidated texts *and* standalone amendment acts, and an
amendment act reads exactly like the real law while containing only the changed
articles. The fetcher warns on `НЭМЭЛТ, ӨӨРЧЛӨЛТ ОРУУЛАХ` in the title, but it
cannot tell that a complete, valid law is simply the wrong law — three of the
first seven IDs were. Read the title the verifier prints.

Finally, the benchmark:

```bash
python eval_retrieval.py --corpus corpus.jsonl --questions questions_answerable.jsonl
python eval_retrieval.py --corpus corpus.jsonl --questions questions_procedural.jsonl \
    --models BAAI/bge-m3            # one model at a time; first run downloads it
```

`questions_answerable.jsonl` is `questions.jsonl` minus the five questions whose
expected law is not in the corpus; it is roughly half `fact` lookups.
`questions_procedural.jsonl` is 18 situational / procedure / multi-hop
questions, the shape the advice product actually has to answer, two of which
expect a refusal. Only questions with `expected_law` are scored.
Both retrieval arms index `heading_path + text`, which is exactly what
`embed_load.py` stores and `HybridRetriever` searches, so the numbers describe
the production configuration.

Qwen3-Embedding ships with a 32k context window; the script caps it at 512
(`--max-seq-length`) because on CPU the full window turned one model into a
seven-hour run (see `eval2.log`).

Remember the numbers are against **synthetic** questions and tell you the
pipeline works, not which model to pick. Replace the question set with real
logged questions before trusting recall@10.

---

## Part 2 — Running the stack

```bash
# Required: the owner login's password, read once, when pgdata is created.
# In .env next to docker-compose.yml, so every compose command has it:
echo "DB_PASSWORD=$(openssl rand -base64 24 | tr -d '/+=')" >> .env
docker compose up -d db redis tei
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 002_deadlines.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 003_review.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 004_sanctions.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 005_reviewers.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 006_review_history.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 007_app_role.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 008_admin.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 009_second_factor.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 010_refusal_reason.sql
docker exec -i police_chatbot-db-1 psql -U traffic -d traffic < 011_faq.sql
docker exec police_chatbot-db-1 psql -U traffic -d traffic -c '\dt'   # sanity

python embed_load.py --corpus corpus.jsonl     # refuses to run without 004
```

There is no default password: without `DB_PASSWORD` every `docker compose`
command stops and says so. Until 2026-12-24 it defaulted to `traffic`, so a
database created before then has that password, whatever `.env` says now:
put `DB_PASSWORD=traffic` in `.env` to keep using it, or change it with
`ALTER ROLE traffic PASSWORD '…'` in psql and then in `.env`. `embed_load.py`
logs in with `PG_DSN`, or else as `traffic` on this host with `DB_PASSWORD`;
the `*DbTest` classes take `IT_DB_PASSWORD`.

`init.sql` runs only when the `pgdata` volume is created; 002–011 are
applied by hand after it, in that order. Re-running 007 resets the backend
role's grants to 007's list: re-run 008, 009, 010 and 011 after it (008 resets
those on `qa_log`: re-run 010 after it). After a schema change:
`docker compose down -v && docker compose up -d db`, then re-apply 002–011.
`down -v` also deletes `review_event`, the review history, `account_event`,
`pii_access`, the question log, every second factor (`staff_totp`) and the
reviewed answers with their history (`faq`, `faq_event`):
export them first once they matter.

The backend logs in as `traffic_app` (007), not as the owner `traffic`. It
can read what the chat and the desk show and set the review columns, and
nothing else: no amount, no law text, no unit rate, no `review_event` row, no
schema change. Give it a password once, at psql's prompt, and hand the same
password to the backend:

```bash
docker exec -it police_chatbot-db-1 psql -U traffic -d traffic -c '\password traffic_app'
read -rs APP_DB_PASSWORD && export APP_DB_PASSWORD   # then: docker compose --profile app up -d backend
```

Outside compose, set `SPRING_DATASOURCE_PASSWORD` (the username defaults to
`traffic_app`). There is no default: without it the backend starts, but
every request that touches the database fails with `password authentication
failed for user "traffic_app"`. `traffic` stays the login for migrations and
`embed_load.py` — keep it off the backend's host. `down -v` drops the role
with the data: re-apply 007 and set the password again.

Accounts (005, 008): one per person, one role each. `qa` (developer) and
`official` work the review desk; a `superadmin` manages those accounts from
the admin site and is the only one who reads citizens' questions. Plan for
one or two super-admins. They are made in `psql`, never from the site: the
backend's role cannot create a super-admin, make an account one, or change
one (008's trigger refuses it). The first one, so the password stays out of
shell history:

```sql
\prompt 'password: ' pw
INSERT INTO reviewer (username, display_name, role, password_hash)
VALUES ('boldoo', 'Болдбаатар Г.', 'superadmin', crypt(:'pw', gen_salt('bf', 10)));
```

The super-admin then creates the `qa` and `official` accounts on the admin
site (Бүртгэл), and each person changes their password from the header
(Нууц үг, at least 12 characters). Every change to an account, from the site
or from `psql`, is appended to `account_event` with who made it. Every
account also signs in with a code from an authenticator app (009): see
"Second sign-in factor" under "Admin site".

### Question log

Each answered question is stored in `qa_log`, the question and the answer
encrypted with AES-256-GCM under a key that exists only in the backend's
environment. In the clear: when, which chunks were retrieved and cited, the
model, grounded or refused, the confidence, the time taken, and for a
refusal the check the answer failed (010: `refusal_reason`, the validator's
own words, which hold rule names, chunk ids and figures, never the question;
the admin site shows it in Mongolian under Татгалзсан шалтгаан). A question
a reviewed answer took is logged with `faq:<id>` as its model, and one whose
reader took a reviewed answer offered with `faq-taken:<id>`: questions
their askers found to be that answer's, which the embedding did not, for
staff to add as its wordings. The client
address is kept only as a keyed hash. Questions are deleted after
`config.qa_log_retention_days` (365), daily at 03:30.

```bash
openssl rand -base64 32        # once; keep it in a password manager, not in the repo
read -rs APP_PII_KEY && export APP_PII_KEY   # also for docker compose (backend env)
```

Without `APP_PII_KEY` the backend logs a warning and stores no question. Keep
the key apart from the database backups: a backup and its key together are
the questions in the clear, and a lost key makes the rows it wrote
unreadable. To rotate, give the new key a new `APP_PII_KEY_ID` and move the
old one to `APP_PII_OLD_KEYS` (`k1:base64`) until its rows age out.

Only an active super-admin reads a question, one at a time, after writing why
(10–1000 characters). The database checks the account and appends who, when
and why to `pii_access` before it hands over the ciphertext
(`reveal_question()`); the backend's role cannot read the encrypted columns
any other way, and cannot change or delete `pii_access`. The admin site lists
every reading (Үзсэн тэмдэглэл).

### Reviewed answers

The model on a small graphics card takes minutes over a question and often
refuses it (items 32, 33). For a question people ask again and again, staff
write the answer once on the admin site (Түгээмэл асуулт), and the chat
serves it at once, without the search or the model, to a question near
enough to it (`011_faq.sql`, `faq/`, item 37).

- **Who.** A qa or official account writes and edits an answer; an official
  who neither wrote nor last edited its text approves it; only an official
  retires one. An edit makes an answer a draft again, approved or not. An
  approval and an edit name the version they were made on: changed since,
  nothing happens and the desk says so, so nobody approves words they have
  not read. The table's trigger holds the same rules whatever the backend
  sends, appends every change to `faq_event`, and refuses a delete by the
  backend.
- **What it rests on.** One to eight provisions in force. Approval records
  the md5 of their text: a corpus refresh that amends or repeals one stops
  the answer being served (Батлагдсан · өгөхгүй байна) until someone sends
  it back to draft (Ноорог болгох) and an official approves it again on
  today's text.
- **Near enough.** The question and up to ten other wordings (how people
  actually ask it; not shown) each have a bge-m3 embedding, read as the
  search reads a question (Latin letters in Cyrillic, from a capital).
  Served when the nearest wording is at least `app.faq.min-similarity`
  (0.93) near, and both name the same licence categories and numbers (Б
  and B are B; C1; 2). Only near, `app.faq.offer-similarity` (0.75) or
  more with the same categories and numbers: its question is offered
  first, and the reader who asked the same takes its answer while the model
  writes its own (item 44). The desk's tester (Турших) shows what a question
  would meet, and why not. When the embedding server or the database does
  not answer, the question goes to the model.
- **What the reader sees.** The answer, its provisions as under a model's
  answer, and Хянагдсан хариулт with the question it was written for and the
  day it was approved: it was chosen because the reader's question is near
  it, not the same. Offered, «Хянагдсан хариулттай асуулт» above the answer
  being written, with the question as a button; taken, the answer comes as
  a turn of its own under that question, and the one being written stops.

### Admin site

One backend serves two separate sites: the citizen site in `web-citizen/`
(`/api/chat`, `/api/laws`, `/api/rules`, `/api/fines`, no login; see "Citizen site") and the admin site in
`web-admin/` (`/api/auth`, `/api/review` for the two review roles,
`/api/admin` for the super-admin).
Every other path is refused, including the old `review.html`, which the admin
site replaces. Each account lands on its own pages: reviewers on the desk
(Хянах, Түүх, and Түгээмэл асуулт: see "Reviewed answers"), a super-admin
on accounts (Бүртгэл, Бүртгэлийн түүх) and the question log
(Асуултууд, Үзсэн тэмдэглэл).

Locally, with db and redis up and the jar built (`cd backend && mvn -DskipTests clean package`):

```bash
# terminal 1: the backend on 8088, plain-http cookie, API docs on
read -rs SPRING_DATASOURCE_PASSWORD && export SPRING_DATASOURCE_PASSWORD   # traffic_app's
SPRING_PROFILES_ACTIVE=local java -jar backend/target/traffic-assistant-0.1.0.jar

# terminal 2: the admin site on http://127.0.0.1:5174, /api proxied to 8088
cd web-admin && npm install && npm run dev
```

Sign-in makes a session kept in redis (`traffic:session:*`, 30 minutes idle),
so any number of backend instances can serve it and a restart signs nobody
out. The cookie is HttpOnly and SameSite=Strict, and Secure unless
`SESSION_COOKIE_SECURE=false` (the `local` profile): **in production the
admin site and its `/api` must be served from one HTTPS origin by a reverse
proxy**, which is also why the backend's port is bound to 127.0.0.1. Both
sign-in steps change the session id; every POST carries the CSRF token from
`/api/auth/me`. The admin site is meant for the internal network or VPN only:
the proxy should not expose it publicly.

A session ends at its next request once its account is disabled, gets a new
role or a new password (from another device, or reset by the super-admin), or
its second factor is reset. Sign-in is limited to 5 failures per name and
address and 20 per address in 15 minutes (429, `Retry-After`); past the limit
the password is not checked. No limit on passwords locks an account for every
address, or anyone could lock any reviewer out. Questions are limited per client address,
`APP_CHAT_PER_MINUTE` (20): a mobile network puts many people behind one
address. The counters are in redis (`traffic:rate:*`), shared by every
instance; while redis is down each instance counts in memory. The address is
`X-Forwarded-For` only from a private-range proxy
(`server.forward-headers-strategy: native`).

`npm run build` writes static files to `web-admin/dist/` for the proxy to
serve; a deep link such as `/review/history` must fall back to `index.html`.

#### Second sign-in factor

Every staff account signs in in two steps, with no switch to turn the second
off: `POST /api/auth/login` checks the password and holds the half-done
sign-in in the session for five minutes, and `POST /api/auth/second-factor`
checks a six-digit code from an authenticator app (TOTP, RFC 6238: HMAC-SHA1,
30-second steps, one step of drift either way) and only then signs the
session in. Any app that reads a QR code works: Google Authenticator,
Microsoft Authenticator, FreeOTP.

An account without a factor sets one up at its first sign-in: after the
password the admin site shows a new secret as a QR code (drawn from the
encoder's matrix, `uqr`) and as text, and the first right code from the app
stores it (`staff_totp`, 009). So a new account, or one whose factor was
reset, should sign in soon after its password is handed over: until then
whoever knows the password can set the factor up. A code signs in once: the
step it was made in is stored, and that step or an older one is refused.
Wrong codes count toward the per-name limit above and also per account from
every address, 10 in 15 minutes: only someone with the password gets to type
one, so this cannot be used to lock anyone out without it. A right password
does not clear the counts; a right code does.

A lost or replaced phone: the super-admin resets the account's factor on
Бүртгэл (Хоёр дахь алхам). The row is deleted, the account's sessions end,
and it sets a new one up at its next sign-in. Check in person that the
request came from that person. A super-admin's own factor, like the rest of a
super-admin account, is reset in `psql`:

```sql
DELETE FROM staff_totp WHERE username = 'boldoo';
```

Setting up and resetting go through two functions (`enroll_second_factor`,
`reset_second_factor`) that check who may and append `second_factor_set` /
`second_factor_reset` to `account_event`; the backend's role can otherwise
only read the secrets and move `last_step`. The secret is stored as base32
text next to the password hash: either alone does not sign in, both together
do, so keep the database backups as safe as the password hashes require.
The issuer the app shows is `app.second-factor.issuer` (Замын хөдөлгөөний
туслах).

### Citizen site

`web-citizen/` is the public site: no sign-in, four pages. Асуух takes a
situation in free text and shows the validated answer as one card: the
summary, numbered steps, the options side by side (never ranked), the penalty
block, each deadline with its day basis and what starts the clock, the cited
provisions with a link to the law's page on legalinfo.mn, and the backend's
disclaimer under every answer. A reviewed answer is labelled Хянагдсан
хариулт, with the question it was written for and the day it was approved. Тусламж has the emergency numbers as phone
links, what the service is and is not, the laws it answers from with the day
their text was fetched (`GET /api/laws`), and what happens to a question.

Дүрэм is Замын хөдөлгөөний дүрэм in full, chapter by chapter, from
`GET /api/rules`: every clause in force, its sub-chunks put back together in
order and the heading line the loader repeats in each one removed, nothing
summarised. A search narrows it to the clauses that contain the words (case
and spacing ignored), shows the line that matched and marks the words; a
chapter can be picked. Торгууль lists the traffic articles of Зөрчлийн тухай
хууль part by part (хэсэг), from `GET /api/fines`: each part's own text and
its sanctions, the amount in ₮ for a person on the row and, opened, every
sanction with whom it applies to, the units, the ₮, licence deprivation and
detention. The articles are `app.fines.articles` (14.7, 11.15, 14.4, 14.5,
14.6). Each amount is a parsed penalty row times the statutory unit, the
backend's arithmetic as in the chat, never the site's; `app.review.gate`
holds them back here as it does there, so with the gate on and nothing signed
off the tab shows the law's text and says no amount is confirmed yet, and with
it off every amount is labelled Тооцоолсон. The rules are cached 10 minutes,
the fines one minute, so a rejected row does not linger in browsers.

```bash
# terminal 1: the backend on 8088, as for the admin site
# terminal 2: the citizen site on http://127.0.0.1:5175, /api proxied to 8088
cd web-citizen && npm install && npm run dev
```

The page posts to `/api/chat/stream` and shows the backend's progress steps
while it waits. When a reviewed answer is near the question, its question
comes first, above them, as a button («Хянагдсан хариулттай асуулт»): the
reader who asked the same takes its answer at once, as a new turn, and the
answer being written stops (`POST /api/chat/reviewed`); the one who did not
reads on. It stays under the model's answer, and under a refusal or an
error. Once the model writes, its summary, steps and options so far
take the steps' place, typed out with a caret at their end, under a line
saying figures and deadlines are shown once checked (item 42). They hold no
figure the backend has not checked, and the penalty, deadlines and sources
come only with the one validated `answer` event, which takes their place.
What the backend's search with the question found comes
within seconds, and the page shows it under the steps as «Хайлтаар олдсон
заалтууд»: each provision's label, its first lines, and its text and
legalinfo.mn link when opened, with a line saying it is a search and not an
answer. It stays under a refusal, an error or a stop. Under an answer, only
what the answer does not cite is listed («… бусад заалтууд»). A question waiting for the model behind others
(`app.llm.max-concurrent`, set to 1 by the profile "cpu") is shown its place
as one line that counts down («Дараалалд хүлээж байна: таны өмнө 2 асуулт
байна»). Each question is answered on its own (the backend keeps no
conversation), one at a time, and waiting can be stopped. The thread lives in
memory only: the browser stores the day/night choice and nothing else, sets no
cookie, and sends no `Referer` to legalinfo.mn. A refusal (`INSUFFICIENT`, or
no citation) is shown as a refusal, without amounts or deadlines.

The card computes nothing: it formats the backend's figures and labels where
each part comes from. A quote is shown as "Хуулийн бичвэрээс" only because the
backend writes it from the provision's own text, not the model; the model's
explanation is labelled "Туслахын тайлбар"; an amount that no official signed
off is headed «Тооцоолсон шийтгэлийн хэмжээ» and says so.

The wording on Тусламж about stored questions restates "Question log" above
(encrypted, hashed address, 365 days, read only with a written reason): change
`qa_log_retention_days` or that policy and the page must follow. That text,
the help text and the emergency numbers are drafts until the institution
approves them.

In production the proxy serves `web-citizen/dist/` at the public origin and
passes only `/api/chat`, `/api/chat/stream`, `/api/chat/reviewed`,
`/api/laws`, `/api/rules` and `/api/fines` to the backend:
unbuffered for the stream (nginx: `proxy_buffering off`), with a read timeout
longer than an answer takes, and unknown paths falling back to `index.html`.
The admin site and the rest of `/api` stay on the internal origin.

TEI on CPU needs about 3.5 GB of RAM while it loads bge-m3 and 2–2.7 GB
afterwards. Under Docker Desktop's default 8 GB VM, with other containers
running, its default `--max-batch-tokens` is killed during warm-up (exit 137);
`--max-batch-tokens 2048 --auto-truncate` loads.

### Refreshing the corpus

Do it before reviewers start, or every changed row needs review again.
Fetch into a new file, compare, then load only what changed:

```bash
# Git Bash. The pipeline runs in containers on this PC: its host Python has
# none of the packages, and Application Control blocks psycopg's native DLL.
# Pages are cached in .cache/ for 7 days.
MSYS_NO_PATHCONV=1 docker run --rm -v "D:\\workspaceLocal\\police_chatbot:/work" -w /work python:3.12-slim \
  sh -c "pip install -q requests beautifulsoup4 lxml && python fetch_legalinfo.py --out corpus.new.jsonl"
```

Text struck through on the page is repealed and is left out (item 40);
`python fetch_legalinfo.py --self-test` and `python ingest_legalinfo.py`
check that, and the rest of the splitting, without fetching anything.
Diff `corpus.new.jsonl` against `corpus.jsonl` (chunk ids added, removed,
changed; check that 3.4 and 14.7 did not move unnoticed), replace
`corpus.jsonl`, back the database up (`pg_dump -Fc`), and load with
`embed_load.py --corpus corpus.jsonl --embed-changed`, which embeds only new
or changed chunks. `--embed-missing` is not enough after a re-fetch: it keeps
the old vector of a chunk whose text changed under the same id.

On a Docker VM that cannot hold TEI, `tei_standin.py` serves the same
`/embed` from TEI's own ONNX weights in about 1.5 GB, and its `check` mode
compares its vectors with the stored ones before anything is written:

```bash
set -a; . ./.env; set +a     # DB_PASSWORD
MSYS_NO_PATHCONV=1 docker run --rm --memory 3600m --network police_chatbot_default \
  -v "D:\\workspaceLocal\\police_chatbot:/work:ro" -v police_chatbot_hfcache:/data:ro -w /work \
  -e PG_DSN="postgresql://traffic:$DB_PASSWORD@db:5432/traffic" -e EMBEDDING_BASE_URL=http://127.0.0.1:8090 \
  python:3.12-slim sh -c "pip install -q onnxruntime 'tokenizers<1' numpy requests 'psycopg[binary]' \
    && (python tei_standin.py serve /data/models--BAAI--bge-m3/snapshots/<rev> &) && sleep 60 \
    && python tei_standin.py check corpus.jsonl \
    && python embed_load.py --corpus corpus.jsonl --embed-changed"
```

`embed_load.py` writes chunks *and* parsed penalty and deadline rows, each
attributed to the хэсэг it came from. `calculatePenalty` and `getDeadlines`
serve them as parsed, labelled as estimates (decision 3: nobody on the police
side verifies rows, and the product promises an estimate, not a ruling). The
numbers still come from the tables and never from the model reading
number-words, so the parsers are what to spot-check after a load:

```sql
SELECT * FROM review_queue WHERE kind='deadline' ORDER BY law_id, article;
SELECT article, part, subject, unit_count, raw_excerpt
FROM penalty WHERE law_id='zorchil' AND article='14.7' ORDER BY part;
```

When no row matches the requested subject, the tool falls back to rows the
parser tagged `unknown` and returns `subject='unknown'` so the model hedges.
`verified_by` / `verified_at` remain as optional bookkeeping for anyone who
does check a row; they no longer gate anything. Reloading a chunk deletes and
re-inserts its penalty rows, which clears that bookkeeping.

Generation:

```bash
docker compose --profile gpu up -d llm       # needs an NVIDIA GPU; serves Qwen/Qwen3-8B
docker compose --profile cpu up -d llm-cpu   # no GPU: a 4-bit Qwen3-4B, to run the chain and no more
```

Decision 1 rules out hosted third-party models: citizen questions must not
leave Mongolia, in development as well as in production. `LLM_BASE_URL` /
`LLM_API_KEY` exist so the backend can point at a *separate on-prem*
OpenAI-compatible server (another vLLM box on the local network), nothing
else. So Phase 1 needs a GPU before answers can be judged at all: without one
the chain runs ("Generation on a CPU"), too slowly and on too small a model
to say anything about them. Retrieval can still be worked on without either,
since the benchmark and `HybridRetriever` never touch the model. Mongolian
output quality is therefore capped by what Qwen3-8B can do; budget
prompt-engineering time accordingly.

### Generation on a CPU

`llm-cpu` is llama.cpp's server with a 4-bit Qwen3-4B (the official
`Qwen/Qwen3-4B-GGUF`, 2.5 GB) on the host port and protocol of `llm`. It
exists to run the whole chain on a PC with no GPU: the model choosing tools,
the tools answering from the database, the JSON, the validator, a site
waiting on the stream. It does not show what answers will be like: a
question that searches the law takes twenty minutes or more, and the 4B gets
the law wrong (below). Like `llm` it is self-hosted: a question goes no
further than the container.

```bash
docker compose --profile cpu up -d llm-cpu   # first start fetches the weights into the llmmodels volume
curl -s http://127.0.0.1:8000/health         # {"status":"ok"} once the model is loaded

# The backend against it, with the profile "cpu" (application-cpu.yml): it
# names the model and has the tools hand the model less law text. Outside compose:
SPRING_PROFILES_ACTIVE=local,cpu java -jar backend/target/traffic-assistant-0.1.0.jar
# In compose:
BACKEND_PROFILES=cpu LLM_MODEL=Qwen/Qwen3-4B LLM_BASE_URL=http://llm-cpu:8080 docker compose --profile app up -d backend
```

The profile "cpu" sets `app.retrieval`: 5 search hits instead of 8, 700
characters of each instead of 1,200, and at most 3,000 characters of an
article from `getArticle` instead of all of it (14.7 is 15,400, 1.8 of
Зөрчил шалган шийдвэрлэх тухай хууль 29,300). Fewer hits miss more: on the
synthetic set recall@5 is 0.727 against 0.800 at 10. That trade is made for
this profile only; the defaults are unchanged. It also samples as Qwen's
card advises for its non-thinking mode (temperature 0.7, top-p 0.8, not 0.2:
near-greedy decoding sent the 4B into loops) and caps an answer at 1,024
tokens (3,072 elsewhere), about six minutes of writing here.

llama.cpp answers under any name; the name is what `qa_log.model` records.
Compose reads `LLM_CPU_THREADS` (default 6: the physical cores),
`LLM_CPU_CTX` (16384, as `llm`), `LLM_CPU_MAX_TOKENS` (2048: where an answer
is cut) and `LLM_CPU_OFFLINE=1` (do not contact Hugging Face again once the
weights are in the volume). Docker Desktop's VM needs about 16 GB (Settings →
Resources): mid-answer the server holds 5 GB and TEI 4.5 GB, more together
than the default 8.

**Measured, 2026-12-23** on a 6-core i5-10400, with `APP_REVIEW_GATE=false`,
asking «Согтуугаар жолоо барьсан бол ямар хариуцлага хүлээх вэ?» twice. The
second time nothing else was running:

| Round | Read | Written |
|---|---|---|
| 1 | 4,281 tokens in 110 s: system prompt, six tool definitions, question, format instructions | the `searchLaw` call: 41 tokens in 10 s |
| 2 | 7,010 tokens in 326 s: eight search hits | the `calculatePenalty` call: 44 tokens in 27 s |
| 3 | 139 tokens in 10 s: the penalty | the `getDeadlines` call: 31 tokens in 21 s |
| 4 | the deadlines | the answer, at 1.3–1.4 tokens a second |

The last round is most of the wait. The first time the answer was 1,170
tokens, written in 13.5 minutes, and the whole question took 25 (a build was
using the same cores for part of it). The second time the model did not stop:
2,621 tokens in 34 minutes when its server was stopped by hand, and it would
have gone on to the end of the context. Hence `--predict`: an answer cut at
2,048 tokens does not parse and is refused, after at most 26 minutes of
writing.

Where the time goes. Mongolian costs this tokenizer 0.63–0.69 tokens a
character, so a request is 4,281 tokens before the model has seen a
provision: the system prompt 1,560, the six tool definitions about 1,500, the
format instructions (the answer's JSON schema) 1,132. Eight search hits add
7,000. And writing slows as the context fills: 8.7 tokens a second with 260
tokens of context, 5 with 3,100, 3.9 with 4,300, 1.4 with 11,400. The hits
cost twice: five minutes to read, and every token of the answer after them
comes at a third of the speed. Threads (6 or 12) and flash attention (on or
off) changed nothing worth having on a 3,100-token prompt: 33–41 tokens a
second read, 4.5–6.6 written. Fewer or shorter hits should, by these
figures: the profile "cpu" now hands back less (above; measured below). The
defaults stay as they are until the 8B's evaluation says otherwise.

What the 4B did with it. The first answer passed the validator and was
wrong. `calculatePenalty` had returned 400 units for drunk driving (14.7 part
5) and the penalty block showed them; the summary above it said "хорин нэгж",
twenty units, which is part 55 of the same article (making a drunk or
unlicensed person drive), cited with a word-for-word quote. Steps, options
and deadlines were empty. The validator read figures in digits only; it now
reads them in words too and refuses that answer (item 19 below). The second
answer never ended. A third question, asked through the citizen site in a
browser («Торгуулийн хуудас авлаа. Гомдол гаргах хугацаа хэд хоног вэ?»), was
over in 277 s because the model went straight to `getDeadlines` and never
searched: the page showed that step after 144 s, the answer was refused as
ungrounded (no citation, or the model's own `INSUFFICIENT`), and the page
showed the refusal.

**With the profile "cpu", measured the same day**, same PC, asking «Сая зам
тээврийн осол гарлаа, одоо яах ёстой вэ?» through `/api/chat/stream`. Asked
before the profile existed, that question took 45 minutes: the answer ran to
the 3,072-token limit in 37.6 minutes, at 1.36 tokens a second with 14,500
tokens of context, and was refused as cut. With the profile, twice:

| | Run 1 (server just restarted) | Run 2 |
|---|---|---|
| Round 1: system prompt, tools, question, format; writes the `searchLaw` call | 3,706 tokens read in 80 s, 40 written in 8 s | 4 read (the rest still cached), 40 written in 8 s |
| Round 2: five search hits; writes the `calculatePenalty` call | 2,752 read in 89 s, 44 written in 15 s | 2,752 in 88 s, 44 in 14 s |
| Round 3: the penalty; writes the `getDeadlines` call | 132 read, 31 written: 16 s | the same |
| Round 4: the deadlines; writes the answer | 598 tokens in 215 s, 2.77 a second | 375 tokens in 133 s, 2.81 a second |
| Whole question | 435 s, answer served | 271 s, refused: the model's own `INSUFFICIENT` |

Writing is twice as fast because the context stays under 7,000 tokens, and
the answer is shorter because the model no longer copies provisions out.
Before the last two changes (quotes still asked for, temperature 0.2) a run
took 285 s and the model wrote 66 tokens of no JSON at all; replaying the
last round (`GenerationProbeTest`, p012) it copied whole provisions into
`quote`, and without `quote` it wrote one sentence into every field until
the limit. Whether the 4B answers is still a coin toss, and when it answers
it is often wrong (above).

So: use `llm-cpu` to see the chain work and to build against real waits.
Judge answers with `GenerationProbeTest#probe` on the GPU.

### A model on a small graphics card

A development PC with a small NVIDIA card (here a GeForce GTX 1650, 4 GB)
can run the same Qwen3-4B much faster than `llm-cpu`, but not from Docker:
Docker Desktop's VM on this kind of PC does not reach the card. Ollama for
Windows runs on Windows itself, puts as many of the model's layers on the
card as fit and the rest on the CPU, and serves the same OpenAI-style API on
127.0.0.1 only.

```powershell
winget install Ollama.Ollama          # signed installer; Ollama 0.40.25 here
# User environment, before Ollama starts. NO_CLOUD keeps every question on
# this PC (decision 1): Ollama can otherwise offer hosted models.
setx OLLAMA_FLASH_ATTENTION 1; setx OLLAMA_KV_CACHE_TYPE q8_0; setx OLLAMA_NUM_PARALLEL 1
setx OLLAMA_KEEP_ALIVE 30m; setx OLLAMA_NO_CLOUD 1
ollama pull qwen3:4b-q4_K_M           # the hf.co/Qwen GGUF failed: "no Location header in response"
ollama create traffic-qwen3-4b -f ollama/Modelfile   # adds a 12,288-token context
```

```bash
SPRING_PROFILES_ACTIVE=local,cpu,ollama java -jar backend/target/traffic-assistant-0.1.0.jar
```

The profile "ollama" (`application-ollama.yml`) comes after "cpu" and keeps
its smaller search results and sampling; it points the backend at Ollama,
names the model, turns thinking off with `reasoning_effort: none` (Ollama's
template ignores Qwen3's `/no_think`; `think: false` did not stop it either),
holds the model to the answer's schema with a limit on every text and list
(`app.llm.answer-limits`, item 39) and allows an answer 3,072 tokens (item
42).

**Measured, 2026-12-24.** Ollama found 3.2 GB of the card free beside the
desktop and put 58% of the model on it, 42% on the CPU. The model writes
about 13 tokens a second (1.1–2.8 on the CPU) and reads a 6,000-token prompt
in 20–30 seconds. A question took 94–171 seconds end to end, against 10–15
minutes on `llm-cpu`.

Faster is not better here. On Ollama, after a search, the 4B wrote its answer
at once in 20 of 20 samples (two questions) and never called
`calculatePenalty` or `getDeadlines`; the same requests on llama.cpp called a
tool 96–99% of the time. Why is not known (the two servers' chat templates
differ). So answers on this profile rarely carry a computed fine, and the
4B's answers are often wrong (items 32 and 33). The deadlines of the
provisions the service's own search found are looked up by the service
before the model's turn, on every profile (item 38). Use it for speed of
iteration on the chain, not to judge answers.

---

## Layout

```
init.sql                  pgvector + pg_trgm schema, penalties, config, audit log
002_deadlines.sql         migration: deadline, procedure, review_queue (apply after init.sql)
003_review.sql            migration: two-stage review columns, review_queue v2, review_progress
004_sanctions.sql         migration: licence deprivation + detention on penalty rows, review_queue v3
005_reviewers.sql         migration: review desk accounts (role qa / official)
006_review_history.sql    migration: append-only review_event + review_history view
007_app_role.sql          migration: traffic_app, the backend's login (reads + review decisions)
008_admin.sql             migration: super-admin, account_event, encrypted qa_log, pii_access, reveal_question()
009_second_factor.sql     migration: staff_totp, the staff's second sign-in factor, and who may set or reset it
010_refusal_reason.sql    migration: qa_log.refusal_reason, which check a refused answer failed
011_faq.sql               migration: faq, faq_event: reviewed answers to frequent questions, four eyes
docker-compose.yml        db, redis, tei, reranker (profile), llm (profile, GPU),
                          llm-cpu (profile, no GPU), backend (profile)

fetch_legalinfo.py        legalinfo.mn -> corpus.jsonl  (LAWS table lives here)
ingest_legalinfo.py       article / clause splitter, amendment stripping
penalties.py              Mongolian number-words -> unit counts
deadlines.py              filing / payment windows -> value, unit, working vs calendar, trigger
find_law_id.py            locate a lawId by title
verify_law_ids.py         confirm what a lawId points at
embed_load.py             corpus.jsonl -> Postgres via TEI (chunks, penalties, deadlines)
eval_retrieval.py         Phase 0 benchmark (BM25 char n-grams, dense, RRF hybrid)
mn_penalty_parse.py       SUPERSEDED by penalties.py; kept for the failing case it documents

corpus.jsonl              generated; 10 laws, ~2.1k chunks
questions.jsonl           60 synthetic eval questions (colloquial + legal register)
questions_answerable.jsonl  the 55 whose expected law is in the corpus
questions_procedural.jsonl  18 situational / procedure / multi-hop questions (advice shape)
term_map.json             colloquial -> legal terminology, for query rewriting

COLLECTING_QUESTIONS.md   intake guide + label schema for real questions
COLLECTING_QUESTIONS_ADDENDUM.md  corrected target mix for the advice product
INSTITUTIONAL_QUESTIONS.md  the three decisions and the questions as sent

backend/                  Spring Boot 3.5 / Spring AI 1.1 (Java 21), Dockerfile
  src/main/java/mn/police/assistant/
    TrafficAssistantApplication.java
    chat/ChatController       POST /api/chat, POST /api/chat/stream (SSE), POST /api/chat/reviewed
    chat/ChatService          Mongolian system prompt, tool wiring, parsing
    chat/ToolLedger           what the tools returned during one request
    chat/AnswerValidator      answer checked against the ledger; failures refuse
    chat/NumberWords          figures the model wrote out in words, for that check
    chat/ScriptGuard          prose that is not Mongolian (Russian, English, another script)
    chat/ModelGate            questions take turns at the model (app.llm.max-concurrent), told their place
    chat/AnswerContract       the JSON shape the model must return
    retrieval/HybridRetriever dense + trigram, RRF, exact article lookup
    retrieval/EmbeddingClient TEI /embed client
    retrieval/LatinMongolian  a question typed in Latin letters, spelled in Cyrillic for the search
    tools/LawTools            searchLaw, getArticle, calculatePenalty, escalateToHuman
    tools/ProcedureTools      getDeadlines, getProcedure
    review/ReviewController   /api/review/{queue,progress,decide,undo,history}
    faq/FaqController         /api/review/faq: write, edit, approve, reopen, retire, history, test a question
    faq/FaqService            a reviewed answer near enough the question, served without the model
    auth/SecurityConfig       who may call what; anything not listed is refused
    auth/AuthController       /api/auth/{me,login,second-factor,logout,password}: staff sign-in, two steps
    auth/Totp                 RFC 6238 codes, base32 secrets, the otpauth:// address
    auth/LoginThrottle        sign-in failures per name and address, wrong codes per account
    auth/StaleSessionFilter   ends a session whose account changed since sign-in
    admin/AccountController   /api/admin/accounts: the desk's accounts and their history
    qalog/QaLogWriter         one encrypted qa_log row per answer
    qalog/QaLogController     /api/admin/questions: the log, reveal with a reason, readings
    pii/PiiCipher, PiiKeys    AES-256-GCM, keys from APP_PII_KEY
    law/LawController         GET /api/laws: the laws answered from, their pages and fetch dates
    law/LawBookController     GET /api/rules, GET /api/fines: the citizen site's Дүрэм and Торгууль
    law/LawBooks              the rules by chapter and the fines by part, from the stored text
    web/RateLimitFilter       questions per client address
    web/OpenApiConfig         makes api/openapi.json say what the JSON holds
    */*Repository             every SQL statement, one class per package
  src/main/resources/application.yml       app.review.gate / app.branding.official switches
  src/main/resources/application-local.yml port 8088, plain-http cookie, API docs on
  src/main/resources/application-cpu.yml   against llm-cpu: Qwen3-4B, less law text per tool call, answers capped, one question at a time

api/openapi.json          the API as the sites see it; written by OpenApiSpecTest
web-admin/                admin site (React + TypeScript + Vite + Tailwind):
                          sign-in, the review desk, the decision history,
                          the super-admin's accounts and question log
web-citizen/              citizen site (same stack, no sign-in): ask, read the
                          validated answer with its provisions; the rules and
                          the fines in full; help page
```

There is no `.env.example` and no hosted-model fallback: decision 1 forbids
sending a citizen question to any server outside Mongolia, in development as
well as production. Sign-off is done on the review desk, never by hand-editing
`verified_by`.

### Backend status

The backend builds and its tests pass (`cd backend && mvn test`). Unit tests
need nothing running. The `*DbTest` classes need a loaded database and run
only when told where it is:

```bash
cd backend
mvn test                                                   # unit tests
IT_DB_URL=jdbc:postgresql://127.0.0.1:5432/traffic mvn test   # + tools, review view, full chat flow
IT_DB_URL=... IT_TEI_URL=http://127.0.0.1:8081 mvn test -Dtest=RetrievalBenchmarkTest
mvn test -Dtest=OpenApiSpecTest   # rewrites ../api/openapi.json after an API change
cd ../web-admin && npm test       # the admin site against a fake backend
cd ../web-citizen && npm test     # the citizen site against a fake backend and answer stream
```

`OpenApiSpecTest` writes `api/openapi.json` on every `mvn test`; commit it
with the change that altered it. The sites build their types from it
(`npm run gen:api`), so a renamed field breaks their type check, not a
reviewer's afternoon.

`ToolsDbTest` and `ChatFlowDbTest` run as the backend's role, `traffic_app`:
the login switches with `SET SESSION AUTHORIZATION`, so it has to be a
superuser, as the compose `traffic` is. A read the backend needs and 007 does
not grant fails there, not in production. `AppRoleDbTest` checks the desk
within the role's grants and everything it must be refused, the accounts and
the question log included. `AdminDbTest` runs the super-admin's side the same
way: account changes and their record, a second factor set up, used once and
reset only by a super-admin, a question written encrypted, refused without a
reason or to a reviewer, then read with one and the reading listed.
`LawDbTest` puts the rules and the fines together from the loaded corpus:
every clause once, in order, no repeated heading; every penalty row of the
listed articles under its part, priced in the unit.

`ChatFlowDbTest` drives the whole path — Spring AI's OpenAI client, real tool
calls against the database, the ledger, validation, both endpoints — with a
scripted stand-in for the model server, so it needs no GPU.
`GenerationProbeTest` replays the final turn against a real model server
(`IT_LLM_URL`) and reports parse rate, validator verdict and script mix.

Questions are stored encrypted rather than redacted ("Question log"). The
review queue's "most asked first" ordering counts `cited_ids` in `qa_log`, so
it has data only once citizens ask.

The citizen site consumes `POST /api/chat/stream` with `{"text": "..."}`:
first, when a reviewed answer is near the question but not near enough to
serve unasked, one `offer` event (`{"faqId", "question"}`: its question, not
how near); `progress` events (`{"step": "Хууль тогтоомжоос хайж байна"}`) while tools
run; one `found` event (`{"hits": [{chunkId, lawId, article, citation, text,
lastAmendedYear}]}`) with what the search with the question found, the law's
own text cut as the model gets it, right after that search and before the
model's first word; `draft` events (`{"situationSummary", "immediateSteps",
"options": [{labelMn, descriptionMn, costMn}]}`), each all of the prose
written so far, at most one every 200 ms; then one `answer` event with the
validated `AnswerContract`, or an `error` event (`{"message": ...}`) when the
model server is down. A client that shows `found` must say it is a search and
not an answer, as the site does, and one that shows a draft must replace it
with the answer and say figures are shown once checked. A draft is not the
model's raw tokens: a number is held back until the two words after it are
written, every text is checked as the answer's are, and at the first figure
no tool returned the drafts stop, so that figure is never shown, not even
for a moment (item 42). A client that shows `offer` must show the question
as offered, not as the answer, and send `POST /api/chat/reviewed` with
`{"text": the question asked, "faqId"}` only when the reader takes it: that
returns the reviewed `AnswerContract`, logged as taken for that question, or
404 (`{"message"}`) when it is not offered for it now (retired, or its law
changed). `POST /api/chat` returns the same contract in
one response, and no offer; there a 503 means the model server is down, not "no answer".
Any other client must show what the site shows: `citations[]` linking to
legalinfo.mn, `penalty` as its own block (headed «Тооцоолсон шийтгэлийн
хэмжээ» unless the row is signed off, with licence deprivation and the
detention alternative when present), `deadlines` always with the day basis
and, when `triggerEventMn` is null, an explicit "confirm the start date with
the office", and `disclaimer` under every answer.

## Advice pivot — what changed and why

| File | Change |
|---|---|
| `deadlines.py` | New. Deadline extraction, 7 self-tests |
| `002_deadlines.sql` | New. `deadline`, `procedure`, `review_queue` |
| `embed_load.py` | Also writes deadline rows, per хэсэг |
| `AnswerContract.java` | Reshaped: `immediateSteps`, `options`, `deadlines`, `disclaimer` |
| `ProcedureTools.java` | New. `getDeadlines`, `getProcedure` |
| `ChatService.java` | Advice-framed prompt; rejects uncited options |
| `questions_procedural.jsonl` | 18 situational / procedural questions |
| `COLLECTING_QUESTIONS_ADDENDUM.md` | Corrected target mix |

**The advice line.** The service says what the options are and what each costs
in time and money. It does not say which to pick. "You should appeal, you have
a good case" is counsel on the facts of someone's matter: it is in no article,
cannot be cited, and is indefensible when the appeal fails.
`hasUncitedOptions()` makes an uncited option set a hard validation failure,
since that is precisely where ungrounded advice would appear.

**Why deadlines are parsed, not read from prose.** Same reasons as fines, plus
two of their own. `долоо хоног` reads literally as "seven days" but is the
Mongolian word for *week*, so `хоёр долоо хоногийн дотор` (two weeks) naively
parses as 2 and 7. And working days are not calendar days: conflating them
shifts a five-day window by two days on a real calendar. Both are stored
explicitly and both are covered by tests.

**Under decision 3 deadlines are estimates too.** The pivot as first drafted
had `getDeadlines` refuse unverified rows. With no named verifier that would
mean the tool never returns anything, so it now serves rows as parsed, and the
prompt and contract require the answer to say the window is read from the law
text and to tell the person to confirm the start date when the trigger is
missing. A wrong appeal window is worse than a wrong fine, which makes
`deadlines.py` the parser to keep extending, and `review_queue` the team's own
spot-check list after every load.

**Procedures are authored, not extracted, and not by the police.** "Which
office, which documents" appears in no law. The `procedure` table holds
team-written steps from published guidance; `getProcedure` serves only rows a
second person has reviewed, and returns nothing otherwise, so the model says
"no procedure found" instead of inventing one. The table is empty today.

## Institutional answers — two versions, one switch

Two sets of answers to the three institutional questions were recorded on
2026-09-03. The first (top of `INSTITUTIONAL_QUESTIONS.md`): data stays in
Mongolia, **no** police branding, **no** human verifier. The second (arrived
later, with `003_review.sql`): data stays in Mongolia, branding **approved**,
**a police official will do the legal sign-off**. They agree on data
residency and disagree on the other two.

Neither derived file is the source. The code does not pick: both regimes are
implemented and selected in `application.yml`, and each default is the one
whose failure mode is safer while the email reply has not been re-read.

| Property | Default | true | false |
|---|---|---|---|
| `app.review.gate` | **true** | `calculatePenalty` / `getDeadlines` serve only rows an official signed off; rejected rows never | serve rows as parsed, labelled as estimates |
| `app.branding.official` | **false** | assistant speaks for the traffic police; official disclaimer | independent tool; "not the police" disclaimer |

Gate on means the product is silent on every fine and deadline until the
review desk has been used — silence is the safe failure. Branding off means
no claim of police authority until that authority is confirmed in writing.
Open the actual reply, settle both, and delete the losing column.

### Two-stage review

`003_review.sql` splits sign-off:

- `qa_by` / `qa_at` — developer. Did the parser read the text correctly?
  Filters parse garbage so the official never sees it. Does **not** open the
  gate. A developer checking their own parser is QA, not authorisation: the
  500-read-as-600, part-6-stored-as-part-1 and officer's-appeal-as-citizen's
  bugs were all found by the person who wrote the parser, which shows the
  check has value and also that it is not sufficient.
- `verified_by` / `verified_at` — police official. Right provision, still in
  force, applied this way in practice. Only this makes a row servable.

Rejected rows (`rejected_at`) leave the queue permanently and are never served.
`embed_load.py` carries all of these decisions across a reload by matching
rows on (part, subject, amount) or (part, kind, duration), so a re-parse does
not throw the official's work away.

**The review desk** is the admin site's main screen (`web-admin/`, see
"Admin site" in Part 2), backed by `ReviewController` at `/api/review/*`. Number keys drive it — `1` accept, `2` reject, `3` skip,
`0` undo — because the reviewer's keyboard is Cyrillic and letter shortcuts
would land on the wrong key. In the legal stage the queue shows only rows that
passed developer QA. It orders by how often the article is cited in `qa_log`,
which is empty until the chat flow runs, so **today it is article-number
order**; the frequency ordering only starts paying off once real questions
are logged. `review_progress` shows how much of the product is open.

The desk needs an account (`reviewer`, 005), signed in on the admin site's
own sign-in screen (`/api/auth/login`; a session, not HTTP Basic, so there
is a sign-out and no browser dialog). The account decides the stage:
a `qa` account sees rows not yet QA'd and can QA-pass or reject them; an
`official` account sees QA'd rows and can approve or reject them, but not a
row the same account QA'd. A decision applies only to a row still in the
state it expects, so a second click, tab or reviewer gets 409 instead of
overwriting the first decision. Undo (`0`) reverts the one decision just made,
by the same account, and only while the next stage has not acted on the row.
The reviewer's name on a decision is the account's username, never a value
the page sends. `/api/chat` needs no login.

Every change to a row's review state is appended to `review_event` (006) by
a trigger, so it is recorded whichever way it happens: from the desk (under
the account), from `embed_load.py` (a reload shows each decision as `removed`
from the old row and `carried_over` to the new one — a `removed` without its
`carried_over` is a sign-off the re-parse dropped because the claim changed),
or by hand in SQL (source `db`, under the database login). A changed amount on
a row that already has a decision is recorded as `claim_edited`. Row ids
change on every reload, so read the history by provision:

```sql
SELECT at, event, source, actor_name, value, reason FROM review_history
WHERE law_id = 'zorchil' AND article = '14.7' AND part = '5.3' ORDER BY at, id;
```

The desk shows the history without SQL. Under the claim on screen is the
history of its provision (same kind, law, article and part, newest first),
including what was decided on the row a reload replaced. It is marked in red
when a decision was lost on reload, when a value was changed after a decision,
or when anything was done directly in the database, and a decision taken
against an article text that has since changed says so. The **Түүх** tab
swaps the desk for a list of everyone's recent events (type filter, "only
mine", 50 at a time); the decision buttons and number keys are off while it
is open, and the desk keeps its place, skips and undo meanwhile. Both roles see all of it
(`GET /api/review/history`, `GET /api/review/history/provision?kind=&rowId=`).

The table refuses UPDATE, DELETE and TRUNCATE. The backend's login,
`traffic_app` (007), has no write on `review_event` at all and cannot touch
its trigger; the trigger writes the history as the owner. Only a login that
can delete rows (the loader's) is recorded as a reload. The owner `traffic`,
a superuser in the compose image, can still do anything, which is why it is
not the backend's login.

Do the developer QA pass yourself before the official sits down. Handing them
raw parser output spends their scarcest resource on work you can do. The 20
deadline rows and the 14.7 penalty rows checked in the run log below are the
first candidates for `qa_pass`.

### What data residency invalidates

Earlier advice was to run Phase 1 against a hosted API so retrieval quality
and Mongolian generation quality could be debugged separately. That option is
gone, and both answer sets agree on it. Consequences:

- GPU procurement moves earlier and becomes blocking.
- Measure Mongolian generation quality on its own before wiring the chat flow:
  run the same 20 prompts through Qwen3 and a second candidate and compare
  code-switching rates. `ScriptGuard.isMongolian()` is that judgment
  (`GenerationProbeTest` reports it), so the harness is a loop around it.
- Bake models into the images and set `HF_HUB_OFFLINE=1`; nothing should pull
  from Hugging Face at runtime (note in `docker-compose.yml`).
- Confirm Postgres, TEI and vLLM are all hosted in-country, not just the app.

## Design decisions worth knowing before you change them

**Lexical search uses `pg_trgm`, not `tsvector`.** Postgres has no Mongolian
text search configuration. The `simple` config does no stemming, so `хууль`,
`хуулийн` and `хуулиар` become three unrelated lexemes and a query for one
misses the other two. Trigram `word_similarity` recovers the shared stem.
`word_similarity` specifically, not `similarity` — the latter penalises long
documents so hard a 3000-character article never clears threshold.

**Retrieval is raw `JdbcClient`, not Spring AI's `VectorStore`.** VectorStore
gives similarity search and metadata filters; it gives you no second lexical arm
and no control over fusion. For Mongolian the lexical arm isn't optional.

**Fusion is RRF, not weighted score blending.** Cosine and trigram similarity
aren't on comparable scales and the right weight shifts per query. Rank fusion
avoids the calibration problem. The lexical arm's RRF weight is
`app.retrieval.lexical-weight`, and it is 0 today: on both synthetic sets
dense alone ranks best (see "Changes — 2026-12-22", item 6). Exact article
numbers never needed it — they go to `getArticle`. A question that names an
offence in everyday words ("архи уучихаад", "үлээлгэх") is searched in the
law's words for it as well, and the two fused the same way (`LawWords`, item
46).

**Chunks are articles, not token windows.** Хууль are split on `N дугаар зүйл`;
Замын хөдөлгөөний дүрэм is a Government resolution numbered `12.1.` with no
зүйл marker, so it is split on top-level clauses instead. Long articles are
sub-chunked on хэсэг with the article heading repeated in every piece.
Amendment annotations (`/Энэ хэсгийг 2020 оны ... хуулиар нэмсэн./`) are
pulled into metadata and stripped from the embedded text.

**The fetcher cuts each page at the Speaker's signature.** legalinfo.mn appends
the English translation after `МОНГОЛ УЛСЫН ИХ ХУРЛЫН ДАРГА ...`, and a naive
extraction swallows all of it into the last Mongolian article. Before this cut
a quarter of the corpus was English, and Иргэний хууль alone contributed ~300
chunks of it. Articles inserted by amendment keep their superscript
(`12¹ дүгээр зүйл` is neither article 12 nor 12.1); the exact-lookup tool
accepts `12^1` and `12-1` as spellings of it.

**Fine amounts never come from the model.** They're spelled out in the law as
Mongolian number-words (`арван таван нэгжтэй тэнцэх хэмжээний төгрөг`) and
denominated in нэгж. The MNT value of one нэгж lives in `config`, not in code
and not in the corpus. It is 1,000₮ per Зөрчлийн тухай хууль 3.4.3; article 3.4
was amended with effect from 2026-11-01, so re-read it then. What the tool
returns is served as an estimate (decision 3): the point of the table is that
the estimate is the law's own number times the statutory unit, not a model's
reading of number-words.

This is enforced, not requested. Every tool call during a request is recorded
in a `ToolLedger`. The penalty and the deadlines an answer shows are not the
model's: the service takes them from the ledger and ignores whatever the
model wrote there. They stay in the schema it is shown only as a cue, cut to
a penalty's two unit counts and a deadline's id, and optional: left out
altogether, they took away the model's reason to look things up first (item
30). The penalty is the `calculatePenalty` result for the first provision
the answer cites that has one (same law and article; of several calls for it,
the one for the part cited, else the one asked for last), and none when no
cited provision has one: a range under an answer that does not cite its
article would have nothing to be read against (item 41). The deadlines are
those the options link by id, then, of each `getDeadlines` call none of whose
results is linked, the first, its shortest window (not for the kind "other",
which holds everything without a kind of its own); of a call's, one set by a
provision the answer cites comes before its shortest. An option's link to a
deadline no tool returned is dropped, not refused (item 38). `AnswerValidator`
refuses the answer if it cites a chunk no tool returned, or if the prose
mentions a ₮ / нэгж amount or a day/month/year
duration that no tool returned, in digits ("400 нэгж") or written out as the
law writes it ("дөрвөн зуун нэгж"). Asked to copy the tools' values, the 4B
wrote penalty blocks of zeros and "deadlines" of 50,000 төгрөг, and was
refused for them; the schema required every field of both, so it had to
write something even with nothing to copy.

A citation is held to the same standard, because the site shows it as the
law. Its law and article are taken from the chunk id, not from what the model
typed beside it. Its `quote` is the opening of the text a tool returned for
that chunk (about 280 characters, without the heading line the loader adds):
the law's words by construction. The model is not asked for a quote, a law or
an article at all, nor for the disclaimer: they are not in the schema it is
shown (`ChatService.modelFormat`), because copying provisions out was most of
what it wrote, and every token is time (minutes of it on a CPU). Should a
model still write a quote, it is kept only when it is found word for word in
that text (whitespace and surrounding quotation marks aside; `…` may join
pieces, in the order they occur). `whyRelevant` is the model's prose and is
figure-checked like the rest, as served: dropped when it is the cited text
copied out (the quote shows that already), cut at about 160 characters
otherwise. The schema asks for one short sentence there, at most 120.

A long article is loaded in pieces (14.7, 62 parts, in nine), and a piece
holds several parts: 14.7:p1 holds parts 1 to 6. A hit is cited to the model
from its first number to the last one in the text it is shown ("14.7 дугаар
зүйлийн 1–6 дахь хэсэг", `Chunk.citationOf`); cited by its first part alone,
it told the model that an offence of part 6 was part 1, and the model asked
`calculatePenalty` for part 1's fine (400 units against 25). In an answer
the model may name the part it means (`part`: "5", or the item "5.3"). It is
kept only when a line of the returned text opens with that number
(`AnswerValidator.partIn`); then the quote is the opening of that part, not
of the piece, and the citizen site labels the citation "14.7.5". A part the
text does not have is dropped, never shown.

**The system prompt is in Mongolian.** Prompting in English and expecting
Mongolian output is the biggest driver of code-switching, which is a documented
weakness for low-resource languages and hits Mongolian particularly hard.
`ScriptGuard` catches what the prompt doesn't: the validator refuses an
answer whose prose has letters of a script other than Cyrillic and Latin,
four Latin words in a row or mostly Latin letters, Russian function words
(two, or one in a long sentence without ө or ү), or 200 Cyrillic letters
without one ө or ү. Links, e-mail addresses and domains are taken out first,
and a name or an abbreviation in Latin letters passes. Each rule was measured
on the corpus: no Russian function word occurs in it, and no sentence of 200
Cyrillic letters lacks both ө and ү.

**PII is redacted at the boundary.** People paste plate numbers and register
numbers when describing an accident. Хүний хувийн мэдээлэл хамгаалах тухай хууль
applies the moment you store them.

## Phase 0 run log — 2026-09-03

Steps 1–4 of the plan were executed on this machine (12-core CPU, no GPU).

**Step 1 — parsers.** 7 penalty cases and the splitter self-tests pass.

**Step 2 — corpus spot-check.** Part counts on the legalinfo page vs the
corpus, for 8 articles across 5 laws: all match. Зөрчлийн тухай хууль 14.7
shows 62 parts on the page and 62 in the corpus. (The first run of this check
found 53 — the splitter was collapsing newlines and hiding part numbers that
followed an amendment note. Fixed; the check is what caught it.)

**Step 3 — load and penalty rows.** 2099 chunks embedded (bge-m3 via TEI) and
2474 penalty rows parsed. Rows are attributed to the part they came from, not
to the sub-chunk's first part. For 14.7 parts 1–10, every unit count matches
the article text; part 5.3 is tagged `unknown` because the sentence says
"торгох" without naming "хүнийг". `mnt_per_unit` is sourced (3.4.3), no longer
a placeholder. No row is marked verified, and under decision 3 none needs to
be: the calculator serves the parsed range as an estimate. Subject breakdown:
1097 individual, 1057 legal_entity, 319 unknown, 1 permit_holder.

**Step 4 — benchmark** on `questions_answerable.jsonl` (55 synthetic
questions, recall@10 unless noted):

| Configuration | recall@1 | recall@5 | recall@10 | recall@20 | MRR |
|---|---|---|---|---|---|
| BM25 char 3–5-gram | 0.345 | 0.545 | 0.582 | 0.691 | 0.432 |
| **bge-m3 dense** | **0.491** | **0.727** | **0.800** | **0.855** | **0.613** |
| bge-m3 + BM25 (RRF) | 0.400 | 0.709 | 0.764 | 0.818 | 0.501 |
| multilingual-e5-large dense | 0.400 | 0.600 | 0.727 | 0.764 | 0.498 |
| e5-large + BM25 (RRF) | 0.400 | 0.600 | 0.709 | 0.782 | 0.486 |
| mpnet-base-v2 dense | 0.364 | 0.491 | 0.564 | 0.673 | 0.427 |
| mpnet + BM25 (RRF) | 0.436 | 0.600 | 0.673 | 0.727 | 0.508 |

Qwen3-Embedding-0.6B was not run: ~4 min per batch of 16 on CPU, a nine-hour
job. Benchmark it on a GPU if it matters.

Two things to read from this, both to be re-checked on real questions:

- bge-m3 is the self-hostable model to start with, and it is the one TEI is
  already serving.
- Adding the character-n-gram BM25 arm **lowers** bge-m3's recall under RRF.
  The lexical arm is still needed for exact article-number lookups ("дүрмийн
  10.4"), but it should not get equal weight in fusion. Before Phase 1, try
  weighted RRF or route article-number queries to `getArticle` instead of
  fusing.

**Advice pivot (same day).** `002_deadlines.sql` applied to the running DB
and `embed_load.py --skip-embed` re-run: 162 deadline rows parsed, each
attributed to its хэсэг. The first classifier pass labelled the authority's
"decide within 5 working days" as an appeal window and an insurer's payout
duty as `pay_fine`; the classifier now reads the verb after the window and
demotes authority-side duties to `other`. 12 self-tests pass. What it finds
in the traffic laws:

| Law / article | kind | window |
|---|---|---|
| Зөрчил шалган шийдвэрлэх 1.12 (4) | appeal | 5 working days from receipt |
| Зөрчил шалган шийдвэрлэх 7.7 (1) | appeal, to court | 5 working days from receipt |
| Зөрчил шалган шийдвэрлэх 7.5 (2), 9.3 (1) | pay_fine (voluntary compliance) | 15 calendar days from receipt |
| Зөрчил шалган шийдвэрлэх 2.2 (2) | appeal (an official's, to the prosecutor) | 3 working days |

Жолоочийн даатгалын тухай хууль has no fixed-day window for the driver to
notify the insurer (only the insurer's own 3-day and 10-working-day duties),
so `notify_insurer` is empty; the answer for question p004 has to come from
article text, not the table. 147 rows are `other` — mostly authority-side
duties and non-traffic laws — and are still served if asked for by kind.
`procedure` is empty; nothing has been authored yet.

**Deadline review, 20 rows against the article text.** All 20 had the right
number, unit and working/calendar basis. Two had the wrong kind, both in
Зөрчил шалган шийдвэрлэх: 2.2(2) is an *officer's* 3-day window to appeal the
prosecutor and was labelled `appeal` (the plausible-wrong case); 1.12(2) is
the citizen's real 5-working-day filing window, written as list items after a
colon, and was missed. Fixed: an official appellant demotes the row to
`other`, and the deadline parser now sees whole top-level parts so it can read
a list head. Two more rows (14¹.10 licence-test validity, 17.3 foreign-licence
validity) are validity periods rather than filing windows; they stay `other`,
which the tool only returns when asked for that kind. 14 self-tests, four of
them real legalinfo sentences.

Final traffic-law rows: appeal 1.12(2) and 1.12(4) 5 working days from
receipt, 7.7(1) 5 working days to court, pay_fine 7.5(2) and 9.3(1) 15
calendar days from receipt. 156 rows overall.

**Coverage.** The spot-check laws were zorchil, zamiin_ab, durem, daatgal,
eruugiin. Зөрчил шалган шийдвэрлэх, now the primary law, was checked article
by article against the page: chapters 1–10 complete, 74 articles, 114 chunks,
and 127k of the page's 160k characters of article text survive into the
corpus — the rest is amendment notes (moved to metadata) and whitespace;
nothing under 30 characters was dropped. The check also exposed a splitter
bug: a cross-reference at the start of a line ("16.4 дүгээр зүйлд заасан
...") was parsed as an article heading, which had produced three phantom
articles in this law (6.14, 6.28, 16.4) and could in any law. Fixed, corpus
regenerated (2098 chunks), and only the 16 chunks whose ids changed were
re-embedded (`embed_load.py --embed-missing`); stale chunks are now deleted
on load.

**Procedural benchmark** (`questions_procedural.jsonl`, 16 scored, run on
the 2099-chunk corpus just before the phantom-article fix; `eval5_procedural.log`):

| Configuration | recall@1 | recall@5 | recall@10 | recall@20 | MRR |
|---|---|---|---|---|---|
| BM25 char 3–5-gram | 0.312 | 0.562 | 0.688 | 0.938 | 0.437 |
| bge-m3 dense | 0.562 | 0.750 | 0.750 | 0.812 | 0.632 |
| bge-m3 + BM25 (RRF) | 0.500 | 0.688 | 0.812 | 0.875 | 0.592 |

Sixteen questions is too few to rank configurations, but the shape differs
from the fact-lookup set: here the BM25 arm *helps* at recall@10 and @20,
because situational questions carry procedural vocabulary (гомдол, хугацаа,
шийтгэвэр) that the character n-grams match directly. Under 0.85 on both
sets, which by the step 7 thresholds means "add the reranker and the query
rewriter before touching embedding models" — once there are real questions
to measure against.

**Review desk (same day, from `new.zip`).** `003_review.sql` applied; the
02 view had to be dropped first because its column types changed. The 17
rows already checked by hand in this log (14.7 parts 1–10, the five
traffic-law deadlines) were marked `qa_pass`; a reload then carried all 17
marks over, which is the preservation logic working. `review_progress` now
reads 12 penalty and 5 deadline rows ready for the official, 2462 and 151
still needing developer QA, nothing signed off. With the default
`app.review.gate=true` the tools serve nothing until that changes.

**Doc audit (same day).** The two old-layout README copies kept under
`files/` still told a reader to point the backend at a hosted API "for
Phase 1" and to sign rows off with a hand-written `UPDATE penalty SET
verified_by=...`. Both are exactly the breaches the decisions forbid, so the
directory is deleted rather than annotated; the root README is the only copy.
`app.branding.official` now defaults to false until the reply is re-read.

**Step 5** needs other people: `COLLECTING_QUESTIONS.md` is the intake guide
and label schema, `COLLECTING_QUESTIONS_ADDENDUM.md` the corrected target mix. **Step 6** is done: the three questions in
`INSTITUTIONAL_QUESTIONS.md` were answered on 2026-09-03 and the decisions are
recorded at the top of that file. **Step 7** runs the same benchmark against
`questions_real.jsonl` once it exists.

## Changes — 2026-12-22

Fixes from a code review, in the order they were made. Each one was a wrong
answer a citizen could have been given.

1. **`calculatePenalty` missed fines stored under list items.** It matched
   `part = '5'` exactly, but the sanction of 14.7 part 5 is stored under its
   items (`5.3`), so drunk driving returned "no penalty found". Parts now match
   themselves and their items (`starts_with(part, '5.')`), and `"14.7.5"`,
   `"5 дахь хэсэг"` and `"5"` all normalise to `5`.
2. **Fines, deadlines and citations were copied by the model unchecked.** Now
   checked against the `ToolLedger`, as described under "Fine amounts never
   come from the model".
3. **`/api/chat/stream` bypassed validation.** It streamed raw model tokens.
   It now streams tool progress and then the one validated answer (and,
   since item 42, drafts held to the same checks).
4. **`getDeadlines` without a law filter answered appeals with the civil
   procedure code** (3-day court appeal windows) and sorted by `value` without
   the unit. It now defaults to the traffic laws, sorts by days with working
   days weighted, and returns the deadline id the answer must link.
5. **Licence deprivation and detention were never parsed.** `penalties.py`
   reads the sanction clause up to the next `;` or sentence end: deprivation
   term (fixed, "up to", range or none) and detention days (e.g. 14.7 part 5:
   400 нэгж, licence 12 months, or detention 7–30 days). `004_sanctions.sql`
   adds the columns and shows them on the review desk.

6. **The lexical arm never returned anything.** It matched the whole question
   with `text %> :q`, which needs most of the question to appear as one
   stretch of an article; 0 hits for 71 of 71 benchmark questions, so search
   was dense-only while the docs said hybrid. It now matches each content word
   (rarity-weighted). Measured through the production code on the loaded DB:

   | `questions_answerable` (55) | R@1 | R@5 | R@8 | R@10 | MRR |
   |---|---|---|---|---|---|
   | pg_trgm lexical (fixed) | 0.273 | 0.509 | 0.545 | 0.582 | 0.371 |
   | **bge-m3 dense** | **0.473** | **0.727** | **0.782** | **0.800** | **0.605** |
   | RRF, lexical ×1.0 | 0.436 | 0.655 | 0.745 | 0.782 | 0.536 |
   | RRF, lexical ×0.3 | 0.382 | 0.745 | 0.764 | 0.764 | 0.529 |

   On `questions_procedural` (16) dense is again best (R@8 0.750, MRR 0.634;
   every fused variant 0.625–0.688 at R@8). As Phase 0 found with BM25, fusion
   costs recall on these sets, and the arm takes seconds per query, so
   `app.retrieval.lexical-weight` defaults to 0 (dense only, lexical not run).
   Re-tune it on real questions, which will carry typos and Latin-script
   Mongolian that synthetic ones do not.
7. **The splitter took a wrapped reference list for an article heading.**
   `11.2 дугаар зүйл, 15.2 …` at a line start became article 11.2. Not in the
   current corpus — the 2026-12-22 re-fetch triggered it — but the next
   re-ingest would have split Зөрчил шалган шийдвэрлэх 1.8 into a phantom
   article. Re-splitting the 2026-09-03 HTML still reproduces `corpus.jsonl`
   exactly.

Also: the backend is a Maven project with the missing application class,
`EmbeddingClient`, `ChatController` and a Dockerfile; Qwen3 thinking is
disabled; the compose TEI service gets the batch limits it needs to start in
an 8 GB Docker VM.

**Run on this machine, 2026-12-22** (12-core CPU, no usable GPU, Docker VM
8 GB shared with other projects). Loaded: 2,098 chunks with embeddings, 2,474
penalty rows (9 with licence deprivation, 9 with detention), 156 deadlines,
0 procedures (002 seeds none until reviewed). 33 tests pass, including
`ToolsDbTest` and `ChatFlowDbTest` against the loaded DB. The jar starts in
~6 s; the review desk loads; `/api/chat` answers 503 with the Mongolian
"service unavailable" message when the model server is down, 400 on empty
input. `backend/Dockerfile` builds (546 MB) and the image boots in ~4 s
against the same DB. Review progress: 2,474 penalties and 156 deadlines need
QA, 0 signed off — with `app.review.gate=true` nothing is served yet.

Search hits for the four probe questions (dense, top 8) show the retrieval
risk on colloquial questions: "Согтуугаар баригдлаа" does **not** retrieve
Зөрчлийн тухай 14.7 (drunk driving) at all, and the camera-fine appeal question
pulls Иргэний хэрэг шүүхэд хянан шийдвэрлэх 170–176 in beside Зөрчил шалган
шийдвэрлэх. The model has to reach 14.7 through `calculatePenalty` or
`getArticle` on its own.

Generation: Qwen3-8B (Q4_K_M, ~5 GB) does not fit next to the other
projects' containers, and the GTX 1650 (4 GB, half in use) cannot hold it.
Qwen3-1.7B (Q8_0) on CPU was probed as a pipeline check, not a quality
estimate: prompts are 6–9k tokens, read at 35–75 tok/s on CPU (2–8 min per
question before the first output token). On 3 of 3 probes it emitted further
tool calls as text (once naming a tool that does not exist) instead of an
answer, and the validator refused all three — the safe failure. Mongolian
answer quality of the 8B is still unmeasured; run
`GenerationProbeTest#probe` on a GPU before anything else.

**Law freshness, 2026-12-22.** All ten laws re-fetched, and the corpus
refreshed and reloaded the same day (see "Refreshing the corpus"): 2,100
chunks, 73 of them new or changed. Unchanged: Зөрчлийн тухай хууль 3.4 (1 нэгж
= 1,000₮ still), all of chapter 14 including 14.7, the appeal and payment
articles of Зөрчил шалган шийдвэрлэх, and Жолоочийн даатгал. Changed: clauses
of Замын хөдөлгөөний дүрэм under Засгийн газрын 2026 оны 405 дугаар тогтоол
(moped and scooter definitions; parents must not let under-18s ride them,
27.2), Замын хөдөлгөөний аюулгүй байдлын тухай 9.6 and 15.4, Автотээврийн
15.6, and non-traffic parts of Зөрчлийн тухай (6.3, 6.20, 10.27, new 10.31),
which account for all 15 new penalty rows (2,474 → 2,489; deadlines 156).
No review decision existed, so nothing had to be carried over. The fetcher
also stopped breaking lines at inline markup: an amendment highlighted in a
`<span>` used to split words (`хүн` / `ийг`), which hurt trigram search and
the penalty parser.

8. **The review desk could open the product without anyone accountable.**
   Anyone who could reach it typed any name and approved; undoing an approval
   also erased the developer's QA; the QA queue kept showing rows already
   QA'd; a failed request (server down, stale row) advanced to the next row as
   if saved; Cancel on the reject prompt still rejected; undo after a skip
   showed the wrong row; scraped article text went into `innerHTML`
   unescaped. Now: accounts and roles (005, `ReviewSecurityConfig`), CSRF on
   every POST, state-checked decisions (409), per-action undo, errors shown on
   the row they belong to, and everything from the server escaped. Tested by
   `ReviewSecurityTest`, `ReviewDbTest` and `src/test/js/review_desk_sim.js`
   (Node, built-ins only), and end to end with curl against the jar.

9. **No record of who decided what.** A decision overwrote the last one and
   undo erased it. `006_review_history.sql` adds the append-only
   `review_event`, written by a trigger on `penalty` and `deadline`, and the
   `review_history` view; see "The review desk" above. `ReviewDbTest` checks
   desk, hand-edit and reload events and that the history cannot be
   rewritten; each of its tests rolls back, so it leaves nothing in a real
   history. Checked end to end: desk decisions through the jar, then a real
   `embed_load.py` reload (2 decisions carried over, 4 events).
10. **The history could only be read in SQL.** The desk now shows the
    provision's history under the claim and a recent-events list behind the
    header button (see "The review desk"). A removal the loader did not carry
    over is flagged as a lost decision, which the raw table leaves the reader
    to work out. Checked: `ReviewDbTest` (3 more tests), the desk simulation
    (a late history answer for a row already left does not land on the next
    one; no decisions from the list), and through the jar after a real
    reload, where a QA'd row whose amount had been edited by hand came back
    as `lost` and in the QA queue. Also fixed: `font: … inherit` is invalid
    shorthand, so the page's title, buttons and citation were in the
    browser's default font.
11. **The backend logged in as the owner.** In the compose image that is a
    superuser: whoever got the backend's credentials could change any fine
    or drop the history's guard. `007_app_role.sql` adds `traffic_app` —
    SELECT on what the backend reads, UPDATE on the review columns only —
    and the backend and compose use it. `log_review_event()` now runs as its
    owner, so the role needs no write on `review_event`, and it believes
    `review.source = 'embed_load'` only from a login that can delete rows:
    any role can set that setting, and without the check `traffic_app` could
    record its own sign-off as a reload's `carried_over`. Checked:
    `AppRoleDbTest` (17 refused statements, the desk round trip, the loader
    disguise); `ToolsDbTest` and `ChatFlowDbTest` as the role, which fail when
    a grant is revoked; and the jar, whose every database session was
    `traffic_app`. Still open: a backend can decide as any active reviewer,
    since checking a reviewer's password is its job.
12. **db and redis listened on every interface.** `"5432:5432"` and
    `"6379:6379"` publish on 0.0.0.0, and Docker's published ports bypass
    host firewalls such as ufw, so anyone on the network could reach the
    owner login with its default password, and redis with none. Both are now
    bound to 127.0.0.1: the backend uses the compose network, and
    migrations, the loader and the tests run on the host. Containers started
    from the old file keep the old binding until recreated
    (`docker compose up -d db redis`; the volumes and data stay).

13. **The desk was a page inside the backend, signed in with HTTP Basic.**
    No sign-out, a browser dialog, and no room for a second site. Now one
    backend serves two separate sites. Staff sign in on the admin site
    (`web-admin/`: React, TypeScript, Vite, Tailwind, in the design sample's
    colours, light and dark) into a redis-backed session: the session id
    changes at sign-in, the CSRF token comes from `/api/auth/me`, a 401 has
    no `WWW-Authenticate` challenge, and any path not listed in
    `SecurityConfig` is refused. The desk moved over unchanged in behaviour,
    with the reject `prompt()` replaced by a dialog, highlighting done
    without `innerHTML`, and the waiting and signed-off counts in the
    header. The API is described in `api/openapi.json` (springdoc, off
    outside the `local` profile), with every response field required and
    nullable exactly when its Java type can be null, and the site's types
    are generated from it. Checked: `SecurityTest` (11 tests: sign-in the
    way the site does it, the pre-sign-in token refused afterwards, sign-out,
    Basic not accepted, unknown paths shut, the role checks), and the site's
    Vitest suite, which ports every scenario of the old Node simulation and
    adds sign-in, sign-out and session expiry; breaking the double-click
    guard or the late-history guard fails it. tei, reranker, llm and the
    backend are now published on 127.0.0.1 only, as db and redis are.

14. **Accounts were made in psql, and anyone with the role could stay signed
    in after being removed.** `008_admin.sql` adds the `superadmin` role, who
    manages the desk's accounts from the admin site: create, rename, change
    role, reset a password, disable, enable (no delete). Every change goes
    into the append-only `account_event` with the account that made it; the
    backend has to name it (`changed_by`), and a trigger refuses what the
    backend's role may not do whatever the backend sends: create or change a
    super-admin, change another account unless a super-admin, change anything
    of one's own but the password. Each person changes their own password (at
    least 12 characters). A disabled account, a new role or a new password
    ends that account's sessions at their next request. Sign-in failures are
    limited per name and address. Every SQL statement is now in a
    `*Repository` class, the backend's own and these alike.
15. **`qa_log` was never written, and stored the question in the clear.** It
    is now written for every answer, with the question and the answer
    encrypted (AES-256-GCM, `APP_PII_KEY`), the client address as a keyed
    hash, and kept 365 days. The backend's role cannot read the encrypted
    columns; `reveal_question()` hands them to an active super-admin only,
    after appending who, when and why to the append-only `pii_access`. The
    admin site shows the log, opens one question after a reason, and lists
    every reading. Questions per client address are limited. Checked:
    `AdminDbTest` and `AppRoleDbTest` against the real schema as
    `traffic_app`; `ChatFlowDbTest` writes rows through the whole chat path
    and decrypts them; `SecurityTest` (17 tests) adds the super-admin's and
    the reviewers' access, both limits and the session ending; `PiiCipherTest`
    shows a value bound to its column and refused when altered; the admin
    site's Vitest suite adds 9 scenarios. An E2E run against the jar, with a
    row encrypted by a separate Node implementation, read back through the
    site.

## Changes — 2026-12-23

16. **A citation's quote, law and article were the model's own typing.** The
    validator checked that a cited chunk had been returned by a tool and
    nothing else about it, while a citation is the one part of an answer a
    reader takes for the law itself. The ledger now keeps the text each tool
    returned; the law and article are read from the chunk id, a quote is
    served only when it is in that text word for word, and a figure in
    `whyRelevant` is checked like any other prose (see "Fine amounts never
    come from the model"). A mismatch repairs the citation instead of
    refusing the answer. Checked: `AnswerValidatorTest` (3 new cases: a
    verbatim quote across a line break and with an ellipsis kept; a
    paraphrase with a changed amount, rearranged pieces, a too-short quote
    and a quote of an unread chunk dropped; a wrong law and article replaced;
    an untraced figure refused), and the whole suite with `IT_DB_URL`.
17. **There was no citizen site.** `web-citizen/` is described under "Citizen
    site". The backend gained `GET /api/laws` (open to read, cached 10
    minutes), which gives the site each law's name, its page on legalinfo.mn
    and the day its text was fetched, so a citation links to its source and
    the header can say how current the text is. Checked: the site's Vitest
    suite (35 tests: the stream event by event, bytes split inside a letter,
    every way of getting no answer, the refusal card, markup shown as text, a
    `javascript:` address not made a link, nothing but the theme stored),
    `SecurityTest` and `LawDbTest` for the endpoint, and a run of the built
    site in headless Edge at phone and desktop sizes, day and night, against
    the jar: the real `/api/laws`, the real refusal with no model server, and
    the real limit through the site's proxy (26 questions at once: 20 served,
    6 refused with 429 and `Retry-After: 60`). **Not checked: an answer from
    a real model.** This PC has no model server, so the answer card was
    rendered from a scripted stream in the real event format.

18. **Every progress step after the first reached the page with the answer.**
    `ChatService` ran its blocking work with `subscribeOn(boundedElastic())`,
    which by default also runs the reader's request for the next event on
    that worker, behind the work. Spring MVC asks for one event at a time, so
    the first step went out and the rest waited. The scripted model of
    `ChatFlowDbTest` answers in milliseconds and could not show it; the first
    real answer did (first step after 196 s, the other three with the answer
    after 1,513 s). Now `subscribeOn(…, false)`. Checked: `ChatStreamTest`,
    which reads the stream as the servlet writer does while the model is held
    back and fails without the change; and the real chain, where the steps
    arrived after 121 s, 474 s and 505 s.
19. **A fine written in words was not checked.** The validator compared the
    prose with the tool results only for figures in digits, and the law
    writes every fine in words. The first real answer copied one from the
    wrong provision and passed ("Generation on a CPU"). `NumberWords` reads
    number-words directly before нэгж, төгрөг, or a day, month or year, with
    working days, weeks and the lower end of a range ("долоогоос гуч хоног"),
    and those figures are held to the rule for digits: one a tool returned,
    or the answer is refused. Also, a digit before an inflected day ("ажлын
    10 өдрийн дотор") was not seen as a duration. Checked:
    `AnswerValidatorTest` (5 new cases, one of them the real answer's
    sentence; number-words that count something else are left alone),
    `NumberWordsTest`, and the whole suite with `IT_DB_URL` (108 tests).
20. **Generation could not be run on this PC.** `llm-cpu` runs it, slowly and
    on a model too small to judge answers by: "Generation on a CPU" has how
    to start it and what was measured. It closes what item 17 left open only
    that far: real tool rounds, real JSON, the validator's verdict on it, the
    `error` event when the model server went away mid-answer (2 s later,
    after Spring AI's two attempts, nothing of the question in the log), and
    the built citizen site in headless Edge against the jar and the model: a
    step shown while it waits, then the refusal card, no console error. **Not
    checked: an answer that is right.** None of the three was.

21. **The backend set no limit on an answer's length.** A model that did not
    stop wrote to the end of the context (34 minutes on `llm-cpu` before it
    was stopped by hand). Every round is now cut at 3,072 tokens
    (`spring.ai.openai.chat.options.max-tokens`, sent as `max_tokens`), and an
    answer the model server reports as cut (`finish_reason: length`) is
    refused even when what was written happens to parse. Checked:
    `ChatFlowDbTest` (every request carries the limit; a cut answer is
    refused with no penalty served).
22. **An answer that drifted out of Mongolian was served.** `ScriptGuard`
    (see "The system prompt is in Mongolian") is now part of the validator's
    checks on every prose field, and `GenerationProbeTest` reports its
    verdict. Checked: `ScriptGuardTest` (real provisions and answers pass,
    with names, abbreviations and links; Russian, English, Latin-script
    Mongolian, Chinese and long Cyrillic without ө/ү are refused) and
    `AnswerValidatorTest` (2 new cases; the refusal reason names the rule,
    never the text).
23. **The citizen site had no Дүрэм and Торгууль tabs.** Both are built
    from the stored law, as described under "Citizen site", from
    `GET /api/rules` and `GET /api/fines`. Checked: `LawBooksTest`
    (sub-chunks back in order, the repeated heading removed, parts found
    with a letter read as a digit, every sanction placed and priced),
    `LawDbTest` against the loaded corpus (27 chapters, every clause once
    and in order; every row of the five articles under its part, 1,000₮ a
    unit; with the gate on only signed-off rows), `SecurityTest` (open to
    read, shut to anything else, cached 10 minutes and 1 minute), and the
    site's Vitest suite (9 new tests).
24. **Staff signed in with a password alone.** Every account now signs in
    with a code from an authenticator app too ("Second sign-in factor"),
    with migration 009. Checked: `TotpTest` (RFC 6238's own test values),
    `SecurityTest` (11 new cases: nothing signed in after the password, a
    wrong code, a code used twice, five minutes, a password changed between
    the steps, setting up with the first code, sessions ended by a reset or a
    new factor and sessions saved before 009, wrong codes limited per account
    from four addresses, the reset only by a super-admin and not of one),
    `AdminDbTest` against the schema (set up once, used once, reset only by an
    active super-admin, recorded, and nothing else writable by the backend's
    role), and the admin site's Vitest suite (4 new tests, the QR code
    among them).
25. **A question on `llm-cpu` took 45 minutes and was refused.** Most of the
    wait was the model reading eight search hits (7,000 tokens, five
    minutes) and then writing up to 3,072 tokens at 1.4 a second, because
    that context slowed every token. The profile "cpu" (application-cpu.yml)
    hands the model 5 hits of 700 characters and at most 3,000 characters of
    an article, samples as Qwen advises (0.7, top-p 0.8) and caps an answer
    at 1,024 tokens; `app.retrieval.*` makes the amounts settings, with the
    old values as defaults. On every profile the model is no longer asked
    for what the service fills in itself: the disclaimer, a citation's law
    and article, and its quote, which is now the opening of the cited text
    (`AnswerValidator.opening`); the prompt asks for a short answer (rule
    13). The same question now takes 4.5–7 minutes ("Generation on a CPU").
    Checked: `ChatPromptTest` (the schema the model is shown, an answer
    without those fields completed by the service, the prompt),
    `LawToolsTest` (an article within its budget), `AnswerValidatorTest`
    (the quote: the model's only when verbatim, else the opening without
    its heading line).

## Changes — 2026-12-24

26. **The format instructions were read again with every question.** They
    followed the question in the user message, and a model server keeps
    only the start of the last prompt it read: about 550 tokens of them,
    some 25 seconds on the CPU, every time. They are now in the system
    prompt, after the rules and before `/no_think`, which is the same for
    every question, so the server reads them once ("Generation on a CPU").
    Checked: `ChatPromptTest` (where the format sits in the system prompt),
    `ChatFlowDbTest` (the user message is the question alone, verbatim with
    its braces; every round carries the same system prompt).
27. **A piece of a long article was cited by its first part.** 14.7:p1
    holds parts 1 to 6 and was shown to the model as "1 дахь хэсэг", which
    invites `calculatePenalty` for the wrong part. A hit is now cited from
    its first number to the last in the text shown ("1–6 дахь хэсэг"; 456
    of the corpus's 512 pieces), the `part` description of
    `calculatePenalty` says to take the number that opens the offence's
    line, and an answer's citation may name its part, which is kept, and
    quoted from, only when the text has it (see "Fine amounts never come
    from the model"). The API's `Citation` has `part`; the citizen site
    labels it "14.7.5". Checked: `HybridRetrieverTest` (ranges, a piece
    that starts or ends at an item, a part inserted by amendment, a cut
    text), `AnswerValidatorTest` (a part named three ways, an item, a part
    the text lacks), `ChatFlowDbTest` (the hits the model is handed, from
    the loaded corpus; the part named and its words shown), the citizen
    site's label test.
28. **The owner login defaulted to the password `traffic`.** Every install
    that did not set `DB_PASSWORD` shared it. Compose now refuses to start
    without it ("Running the stack"), and `embed_load.py` builds its
    connection from it when `PG_DSN` is not given. A database created
    before keeps its password: `DB_PASSWORD=traffic` in `.env` keeps using
    it.
29. **On one CPU slot, two questions slowed each other and the second
    waited unseen.** `ModelGate` lets `app.llm.max-concurrent` questions at
    the model (1 under the profile "cpu"; 0, no limit, by default), in
    order. A question keeps the model for all its rounds, so another's
    rounds never push its prompt out of the server's cache, and one that
    waits is told how many are ahead; a reader who leaves gives up the
    place. Checked: `ModelGateTest` (order, the count told and counted
    down, a place given up, a turn closed twice), the citizen site (the
    count replaces itself on one line).
30. **The model copied the fine and the deadlines into its answer.** It
    wrote `calculatePenalty`'s and `getDeadlines`' results out again in
    `penalty` and `deadlines`, some 300 tokens a question, and a 4B often
    got a digit or a field wrong, which refused the answer. It now writes
    neither: the service shows the last `calculatePenalty` result for a
    provision the answer cites, and the deadlines its options link by
    `deadlineId`, then each `getDeadlines` call's shortest (see "Fine
    amounts never come from the model"). The format still lists a small,
    optional `penalty` {unitsMin, unitsMax} and `deadlines` [{id}]: with
    them gone, the chance that the 4B's first turn was a search fell from
    0.99 to 0.38–0.43 (the first token's probability, on Ollama); with the
    small shape it is 0.93–0.98. The summary comes first, and `whyRelevant`
    is short: 120 characters asked, cut at 160 when shown, dropped when it
    copies the provision. Its description is gone, because the 4B wrote the
    description itself into every citation. Checked: `AnswerValidatorTest` (the model's fine and
    deadlines ignored; a fine only for a cited provision; linked deadlines,
    then each call's shortest; `whyRelevant` cut and dropped),
    `ChatPromptTest` (field order, what is required, the small shapes),
    `ChatFlowDbTest` (a fine written in `penalty` is not shown).
31. **Why an answer was refused was not kept.** `qa_log` said only that it
    was. `010_refusal_reason.sql` adds `refusal_reason`, the validator's
    reason in the clear, cut at 300 characters (it names chunk ids and
    figures, never the question's words), and the admin site's question log
    shows it in Mongolian with the detail beside it ("Question log").
    Checked: `AdminDbTest` (kept and listed), `ChatFlowDbTest` (null when
    served, the reason when refused), the admin site's tests.
32. **The first search was the model's, and it often lost the question.**
    Asked which vehicles a B licence covers, the 4B searched "… тээврийн
    осол" (a traffic accident, in no word of the question) and got the
    rules for an accident. Another time it wrote the search out as its
    answer. The service now searches with the question as typed before the
    model's first turn, and hands the model the hits as if it had searched
    (`ChatService.conversation`). The model may search again, in the law's
    own terms. When that search fails, the model searches as before. It
    saves a round: 15–25 seconds of writing a query on the GPU. Measured on
    Ollama, 2026-12-24, four questions:
    - The licence question in Cyrillic found Дүрэм 2.1, 2.3 and 2.4 first.
    - In Latin letters it found the definitions in 1.2, not 2.1.
    - The drunk-driving question found zamiin_ab 27 and eruugiin 16.2, not
      zorchil 14.7.
    - No question got a second tool call after the search.
    - Each answer took 168–218 seconds, at 7–10 tokens a second.
    - Three of the four were refused: two for a deadline id no tool
      returned, one cut at the token limit.

    Checked: `ChatFlowDbTest`. The first request carries the question, then
    the search as a call with the question as its query, and its hits. A
    failed search leaves the question alone, and the model searches.
33. **A question of fact got steps and options.** Asked what a B licence
    allows, a model wrote what to do next, and nothing it wrote was the
    answer. The system prompt now names two kinds of question. A question of
    fact is answered in `situationSummary`, in one or two sentences from the
    provision cited, and `immediateSteps` and `options` stay empty. A
    situation gets what to do, the options and the time limits, as before.
    Its examples are not questions this README measures. Checked:
    `ChatPromptTest`. On the 4B on Ollama it did not take. Asked the
    licence question in Cyrillic, it wrote the question back as the
    summary, and it listed every category from A to M as an option, as if
    a B licence allowed each. The validator served that answer, because
    every option cites 2.1, which holds those words.
34. **Generation could only run on the CPU.** The profile "ollama" runs
    the same 4B on a small graphics card through Ollama for Windows ("A
    model on a small graphics card"). It is several times faster, but on
    Ollama the model rarely calls the tools after a search.
35. **The reader saw nothing of the law until the model had finished.** On
    the GPU that was three minutes, and when the answer was refused, there
    was nothing at all. The stream now sends a `found` event with the hits of
    the search with the question, right after it, before the model starts.
    The citizen site shows them while the answer is written, and keeps them
    under a refusal ("Citizen site"). They are the law's text from the
    database, labelled as a search and not an answer. Checked:
    `ChatStreamTest` (the event goes out while the answer is still being
    written), `ChatFlowDbTest` (once, right after the search, the hits the
    model got; over HTTP as `event:found`), the citizen site's tests (shown
    while waiting; kept under a refusal; under an answer only what it does
    not cite; a hit without text left out; the chapter line not shown).
36. **A question typed in Latin letters found the wrong provisions.** Many
    people type Mongolian in Latin letters ("joloonii unemleh"), and the
    embedding model does not match that to the Cyrillic law.
    `LatinMongolian` spells such a question in Cyrillic before the search.
    One Latin letter stands for several Cyrillic ones ("u" for у, ү and
    sometimes ө; "ii" for ы and ий), so it tries each spelling the letters
    and Mongolian vowel harmony allow, and keeps the one that is a word of
    the law (11,396 words, read from `chunk` on the first such question):
    "hun" is хүн, not хун. Question words the law never uses are fixed ("ve"
    is вэ, not үе). The search's query also starts with a capital, whatever
    the script: bge-m3 tells "торгуулийг" from "Торгуулийг". Measured on
    twelve questions, each typed in Cyrillic and in Latin letters, top 5
    hits:
    - Raw Latin found 1 of the Cyrillic question's 60 hits, and its first
      hit among its first three for 0 of 12.
    - Spelled in Cyrillic: 57 of 60, and 12 of 12.
    - The same Cyrillic questions in lower case: 45 of 60, and 10 of 12.

    The question itself reaches the model as typed; the search call shows it
    the Cyrillic. Checked: `LatinMongolianTest` (spellings, the law's words
    deciding, question words, capitals, a failed read of the words tried
    again), `ChatFlowDbTest` (a Latin and a lower-case question searched as
    written Cyrillic).

37. **The same questions waited minutes for the model, and were often
    refused.** Staff now write the answer to a frequent question once; an
    official who did not write it approves it; the chat serves it at once to
    a question near enough ("Reviewed answers"). How near is near enough was
    measured with TEI (bge-m3) on four questions, each against paraphrases,
    near misses (the same words about something else: a C licence for a B,
    a drunk driver's passenger, a second offence), the other questions'
    paraphrases and unrelated questions. Cosine similarity to the question:

    | | n | lowest | median | highest |
    |---|---|---|---|---|
    | Paraphrase | 12 | 0.688 | 0.863 | 0.943 |
    | Near miss | 12 | 0.574 | 0.728 | 0.866 |
    | Another question's paraphrase | 36 | 0.344 | 0.487 | 0.651 |
    | Unrelated | 20 | 0.343 | 0.455 | 0.592 |

    No threshold tells paraphrases from near misses: the C licence question
    was 0.856 near the B licence one, nearer than half the B question's own
    paraphrases. A miss costs a slow answer from the model; a false match
    serves another question's answer labelled as reviewed. So: 0.88, above
    the nearest near miss (0.866); the same licence categories and numbers
    in both, which the C licence fails at any similarity; and other
    wordings, since at 0.88 only 4 of the 12 paraphrases reached their one
    question. Checked: `FaqDbTest` (as the backend's role: four eyes, a
    version changed since it was read, the trigger refusing what the
    backend must not do, an amended or repealed provision, categories,
    wordings, the threshold, an embedding server down), `FaqServiceTest`
    (categories and numbers), `ChatFlowDbTest` (served with no model call,
    no search and no steps, logged as `faq:77`), `ChatPromptTest` (the model
    can neither see nor set `reviewed`), the admin site's tests (writing,
    approving one's own and another's, a refusal, a changed law, editing,
    the tester) and the citizen site's (the label).
38. **Asked how long one has to appeal a fine, the 4B was refused, or
    answered nothing.** Of eleven questions on the GPU, ten were refused:
    six cut at the token limit, four for an option linked to a deadline no
    tool returned (`qa_log`). The 4B had numbered its options 1, 2, 3 in
    `deadlineId` without calling `getDeadlines`, which it never calls on
    Ollama (item 34); and when it wrote the window it had read in the law
    ("ажлын 5 өдрийн дотор", Зөрчил шалган шийдвэрлэх тухай хууль 7.7), that
    was refused too, a duration no tool had returned. What it did serve
    restated the question as the summary, copied the rules as steps
    ("Хугацааг getDeadlines-аас авна.") and gave one option three times,
    with confidence HIGH. Now:
    - a link to a deadline no tool returned is dropped, not refused: the
      deadlines shown are the service's, and a duration in the prose is
      still checked against the tools;
    - after its search with the question, the service calls `getDeadlines`
      itself for each kind of deadline (but "other") the provisions found
      set, in the traffic laws and under the review gate, as `getDeadlines`
      does without a law id, and hands the model the calls and their
      results as its own. Shown when nothing is linked: of a call's
      deadlines, one set by a provision the answer cites, else its
      shortest;
    - a summary, an escalation, a step or an option that is the question
      word for word, holds a tool's name, or is a word or two of no
      Cyrillic letter ("INSUFFICIENT", "MÉDIO" as an escalation) is
      dropped, and so is a step or an option written twice; an answer left
      with no summary, step, option, penalty or deadline is refused ("the
      answer only restates the question", shown in the admin site).

    Measured on Ollama, one run each, the format's names as they are and
    with `situationSummary` shown to the model as `answer`:

    | Question | Before | After | `answer` |
    |---|---|---|---|
    | Appeal window for a fine | served, said nothing | served: 5 days, the 5-working-day deadline linked by its id | cut |
    | B licence, Cyrillic | served, the question as summary | served: B right, A and C listed with it | cut |
    | B licence, Latin letters | served, "see 2.1" | served: "a B licence holder may ride an A motorcycle", wrong | cut |
    | Drunk driving | cut | — | — |
    | Accident | cut | — | — |

    So the names stay. The cut answers had copied whole provisions (some
    300 characters each) into option texts, costs, steps and "why
    relevant", 2,500–2,900 characters, at about 1.8 characters a token.
    `presence_penalty` 1.5, which Qwen's card offers against repetition
    and Ollama applies (same output twice at temperature 0, another with
    it), cut neither, and wrote a Portuguese escalation; it is not set.
    Checked: `AnswerValidatorTest` (the link dropped, a duration still
    refused, what is dropped and what is kept, with and without the
    question), `ChatFlowDbTest` (the deadline calls before the model's
    turn, none for drunk driving), `ToolsDbTest` (the kinds a provision
    sets, not "other", not the civil code, none under the gate).
39. **On Ollama an answer that copied provisions out was cut at the token
    limit, and refused.** The prompt asks for one sentence a step; the 4B
    wrote a provision, and the same one in several fields. On the profile
    "ollama" the request now carries the answer's schema as
    `response_format`, with a longest length for every text (the summary
    300 characters, a step 140, an option's description 160, its cost 100)
    and a largest count for every list (4 steps, 3 options, 3 citations);
    Ollama turns a schema into a grammar and cannot write past it
    (measured: a 60-character limit stopped the text at 60, a 2-item one
    the list at 2, at the same 14 tokens a second, with the tools in the
    request too). The longest answer the schema allows is some 1,800
    tokens, so `max-tokens` there is 2,048. A text stopped at its limit is
    cut back to its last sentence when that is past half of it, else to
    its last word, and "…". Held to the schema the model writes only the
    answer, no tool call: on Ollama it made none after the search anyway
    (item 34), and the search and the deadlines are the service's (item
    38). Measured on Ollama, one run each:

    | Question | Tokens | Seconds | Result |
    |---|---|---|---|
    | Appeal window for a fine | 644 | 99 | served, the 5-working-day deadline linked |
    | B licence, Cyrillic | 1,215 | 142 | served, the categories garbled |
    | B licence, Latin letters | 732 | 97 | served, weak |
    | Drunk driving | 1,378 | 178 | refused: "нэг сарын" (Замын хөдөлгөөний аюулгүй байдлын тухай хууль 27.1, a fine in minimum wages, copied out) |
    | Accident | 1,539 | 211 | served with "Тооцоолсон хэмжээ: 1000000 МАН" |

    None was cut; the accident answer would have been at the old 1,536.
    Its amount was the model's: the money check knew ₮, төгрөг and нэгж,
    not МАН. It now also reads MNT, МНТ and МАН (each a word of its own),
    refuses a number of four digits or more in an option's cost that no
    tool returned, whatever follows it, and drops an escalation of a word
    or two ("мэдэхгүй"). Checked: `ChatPromptTest` (every text and list of
    the schema has its limit, what the model is shown is unchanged, the
    cut back), `AnswerLimitsFlowDbTest` (every request carries the schema
    beside the configured model, limit and tools; a text stopped at its
    limit is served cut back), `ChatFlowDbTest` (no schema by default),
    `AnswerValidatorTest` (the currency's code, a bare number in a cost,
    the escalation).
40. **Repealed law was loaded as law in force, and the search hid what it
    found.** Asked about drunk driving, the search on the profile "cpu"
    found Замын хөдөлгөөний аюулгүй байдлын тухай хууль 27 first, and the
    model copied out its fine in minimum monthly wages (item 39). That
    article was repealed on 2015-12-04. legalinfo.mn keeps repealed text on
    the consolidated page, struck through (`<s>`, `<strike>`), beside the
    note that repealed it, and strikes a word an amendment took out of a
    sentence that stays. `fetch_legalinfo.py` unwrapped those tags as
    formatting, so all of it was loaded, 375 struck passages and some 65,000
    characters:
    - articles 26–54 of Замын хөдөлгөөний аюулгүй байдлын тухай хууль;
    - part 3 of Зөрчлийн тухай хууль 14.7, drunk driving, repealed on
      2023-12-07. Part 5, rewritten the same day, is the offence now. Part
      3.2's 400 units and licence year were served as a fine of their own;
    - the old 70 km/h of Дүрэм 12.5.

    Struck text is now left out, as is text styled line-through. A note that
    a whole article was repealed no longer counts as an amendment of the
    article before it (`ingest_legalinfo.py`).

    Found, the provision was still not shown. 14.7:p1 held parts 1–6 in
    1,758 characters, and the model was shown its first 700; part 5 starts
    at character 712. Two changes:
    - Зөрчлийн тухай хууль's long articles are cut one part per chunk
      (`split_long_article(one_part_each=True)`). Each of its parts is an
      offence with its own fine. Grouped up to 1,800 characters, unrelated
      offences shared one vector. The other laws are cut as before, byte
      for byte.
    - A hit longer than `hit-chars` shows its heading line and the parts
      that share the most words with the query, matched by their first four
      letters, a rarer word counting more, in order, with "…" where parts
      are left out (`LawTools.excerpt`). With no word in common it shows
      its opening, as before. It is cited from the first part shown, and a
      part shown with its items as that part: "14.7 дугаар зүйлийн 5 дахь
      хэсэг", not "5–5.3".

    The reload used the 2026-12-22 cache, with no fetch:
    - chunks: 2,100 became 2,675. Зөрчлийн тухай хууль went from 429 to
      1,073, 125 repealed chunks were removed, and 1,020 were embedded
      again;
    - fine rows: 2,489 became 2,426, seven of them in chapter 14, 14.7
      part 3.2 among them;
    - deadline rows: 156 became 149.

    No review decision, reviewed answer or procedure existed to carry over.
    Dense retrieval on the benchmark questions, by `RetrievalBenchmarkTest`'s
    rule:

    | Questions | Corpus | R@1 | R@5 | R@8 | R@10 | R@20 | MRR |
    |---|---|---|---|---|---|---|---|
    | answerable (55) | before | 0.455 | 0.727 | 0.782 | 0.800 | 0.836 | 0.595 |
    | | repealed text removed | 0.564 | 0.691 | 0.727 | 0.782 | 0.855 | 0.643 |
    | | and one part per chunk | 0.545 | 0.745 | 0.800 | 0.800 | 0.873 | 0.652 |
    | procedural (16) | before | 0.562 | 0.750 | 0.750 | 0.750 | 0.812 | 0.632 |
    | | after both | 0.562 | 0.750 | 0.812 | 0.812 | 0.875 | 0.644 |

    Removing the repealed text alone moved the 1,800-character groups of
    14.7, and the phone question lost the article: 2nd became beyond the
    20th. One part per chunk brought it back to 7th. Tried on chapter 14
    alone first, it beat parts grouped up to 700 characters (R@5 0.745
    against 0.727).

    | Question | Before | After |
    |---|---|---|
    | "Согтуугаар жолоо барьсан бол үнэмлэхийг хэдэн жилээр хасдаг вэ?" | 8th | 2nd |
    | "Согтуугаар баригдлаа. Одоо юу болох вэ…" | beyond the 20th | 6th |
    | The drunk-driving question of item 39 | 14.7:p1 6th, part 5 not shown | 14.7:p5 1st, all 554 characters shown |

    Asked again on Ollama, the answer was refused after 225 s for "нэг
    жилээс". That is a licence term from Эрүүгийн хууль 27.10, found beside
    14.7, and no tool returned it: the 4B did not call `calculatePenalty`.

    Checked:
    - `fetch_legalinfo.py --self-test`;
    - `ingest_legalinfo.py`: struck text, a repealed article's note, one
      part per chunk, grouping as before;
    - `LawToolsTest`: the excerpt and its citation;
    - `HybridRetrieverTest`: where parts start, the citation;
    - `ChatFlowDbTest`: a hit is cited from the first part shown;
    - the whole suite: 199 tests.

41. **The 4B had no fine to give: the service now looks it up.** On Ollama
    the 4B did not call `calculatePenalty` (item 40), so an answer about a
    fine had no amount, and a licence term it wrote out was refused. Before
    the model's turn the service now asks, as it does for deadlines (item
    38), for the fine of each hit that shows one part, as an individual
    (`ChatService.conversation`, calls `penalty_found_1`, `_2`):
    - one part: `Chunk.onlyPart`, the part's number when every number in
      the text shown is that part or its items, so 14.7:p5 and an excerpt
      of part 5 alone, not a hit that shows parts 1–6;
    - the first two hits that have a fine (`FOUND_FINES`). Handed the fines
      of all five hits (14.7 part 5, 400 units; Эрүүгийн хууль 27.10 part
      5, 14,000; 27.2, 27,000; 14.11 part 4, 15), the 4B listed all four as
      the cost of an appeal;
    - an individual: `calculatePenalty` falls back to the rows whose subject
      the parser could not tell, as before, and says so in its result.

    Which fine the answer shows changed with it. Of several provisions
    cited, it was the last call for any of them. Asked about drunk driving,
    the 4B cited 14.7 part 5, then 27.10 part 5 and 27.2 (railways), and
    27.2's 27,000 units were shown. It is now the fine of the first provision
    cited that has one, and of several calls for one article, the call for
    the part cited, the citation's or else its chunk's ("zorchil:14.7:p5"),
    an item counting as its part (`AnswerValidator.penaltyFor`, `partCited`).

    Rule 6 of the system prompt gave as its example "Гомдол гаргах боломжтой,
    хугацаа нь X хоног, ийм зардалтай", and the 4B wrote an option "Хугацаа
    нь X хоног, ийм зардалтай". The example is now "Гомдол гаргах боломжтой",
    with no blanks to fill.

    Asked "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?" on Ollama
    (temperature 0.7, so each run is a draw):

    | Run | Seconds | Served |
    |---|---|---|
    | before the last two changes | 289, of them a wait behind another question | HIGH, 27,000 units shown, the four fines as an appeal's cost, an option "Хугацаа нь X хоног" |
    | after | 172 | refused: "400 төгрөг" in the text. The fine is 400 units, 400,000 ₮ |

    The refusal is the check doing its work: 400 ₮ is not the fine. Both
    times the search found 14.7 part 5 first and its 400 units were looked
    up; the first run's citations now show those 400 units
    (`AnswerValidatorTest`).

    Checked:
    - `HybridRetrieverTest`: `onlyPart`;
    - `AnswerValidatorTest`: the first provision cited, the part cited
      before the last call, `partCited`;
    - `ChatFlowDbTest`: 14.7 part 5's fine is looked up, 400 units, a year's
      licence or 7–30 days, at most two, each call with its result;
    - the whole suite: 203 tests.

42. **Answers were served cut, and nothing of one showed for minutes: the
    answer is now shown as it is written.** On Ollama the 4B wrote up to the
    limits of item 39, and a text stopped at its limit was cut back to its
    last word when its last sentence ended before half the limit: a step
    ending "…14.11 дугаар зүйлийн 4…" was served. Two changes.

    The limits are higher: the summary 500 characters, a step 220, an
    option's description 240, its cost 160 (were 300, 140, 160, 100). The
    longest answer they allow is some 3,700 characters of prose and ids,
    about 2,400 tokens of this Mongolian, so `max-tokens` on the profile
    "ollama" is 3,072 (was 2,048). A text stopped at its limit is cut back
    to its last sentence wherever that ends, and only a text with no
    sentence end is cut at its last word, with "…" (`ChatService.cutBack`).

    The answer is streamed. The service reads the model's reply as it comes
    (`ChatClient.stream()`, the tools still run inside it) and sends a
    `draft` event at most every 200 ms: the summary, steps and options
    written so far, read from the unfinished JSON (`PartialJson`). What is
    shown is held to what the answer is held to (`AnswerDraft`):
    - a text being written is shown to its last whole word;
    - a number, and a run of numbers, is held back until two words follow
      it: the unit decides what it is ("400 нэгж" is the fine, "400 төгрөг"
      is not);
    - each text shown is checked as the validator checks the answer's, the
      amounts and durations against what the tools returned
      (`AnswerValidator.Figures`) and the script (`ScriptGuard`);
    - at the first text that fails, no draft follows. The answer will be
      refused, and the refusal takes the draft's place.

    The penalty, the deadlines and the sources are not in a draft: they
    come with the validated answer, which takes the draft's place as
    before. Cut at the token limit, the answer is refused as before. A new
    progress step, «Хариултыг бичиж байна», comes with the first word. The
    citizen site types the draft out at an even pace, with a caret at its
    end, under the step the backend is at, and says figures and deadlines
    are shown once checked (`DraftView`); under reduced motion the text is
    there at once. Тусламж no longer says an answer is shown only once
    checked.

    Asked "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?" on Ollama
    (temperature 0.7, so each run is a draw):

    | Run | First text shown | Drafts | Answer | Result |
    |---|---|---|---|---|
    | item 41, not streamed | with the answer | none | 172 s | refused: "400 төгрөг" |
    | streamed, 1 | 62 s | to 282 s, 397 characters | 368 s | refused: "0 төгрөг" |
    | streamed, 2 | 60 s | to 109 s, 472 characters | 216 s, 909 tokens in 157 s | refused: "0 төгрөг" |

    Both drafts showed «400,000 төгрөг» as the cost of paying the fine,
    which `calculatePenalty` returned, and stopped at an option whose cost
    was "0 төгрөг": no tool returns a zero, so the answer was refused as
    the draft foresaw. The model then went on writing for 86 s and 107 s
    (the deadlines and the sources) before the refusal took the draft's
    place.

    The writing is slow because of the prompt, not the stream. Measured
    at temperature 0 with this item's schema, 300 or 400 tokens:

    | Prompt | Streamed | Not streamed |
    |---|---|---|
    | 50–88 tokens | 10.8 tokens a second | 11.8 |
    | 6,005 tokens of 14.7 and 27.10, the same each time | 6.9–8.9 | 8.0–8.7 |

    The schema's new limits cost some 8% (11.8 tokens a second against
    12.9 with item 39's, short prompt). Another program used 27–43% of the
    card while Ollama was idle. The backend now logs, after each answer,
    its length in characters and tokens and how long it took from the first
    word ("answer written"; `stream-usage` on the profile "ollama"), counts
    only.

    Checked:
    - `PartialJsonTest`: an unfinished string named, a key, number or
      escape cut off left out, nothing before the object;
    - `AnswerDraftTest`: a word being written, a figure held until its
      unit, digits and number-words alike, a figure no tool returned
      holding the draft, a large number in a cost, a reasoning block before
      the JSON, a new round;
    - `ChatPromptTest`: a text cut back to an early sentence, the new
      limits;
    - `ChatFlowDbTest`: the stand-in model streams its reply in pieces; the
      drafts grow and the validated answer follows them; a figure no tool
      returned is in no draft; the HTTP stream carries `draft` events
      before the answer;
    - `AnswerLimitsFlowDbTest`: a summary past 500 characters served cut
      back to its last sentence;
    - the citizen site: a draft typed out and replaced by the answer, one
      with nothing written not shown, shown at once under reduced motion;
    - the whole suite: 217 tests; the citizen site's: 54.

43. **"0 төгрөг" refused the answer, and the reader waited for the model to
    finish one that could only be refused.** Twice the 4B wrote an option
    that costs nothing as "0 төгрөг" (item 42). No tool returns a zero, so
    the answer was refused, and so it should be: that the option is free is
    the model's claim. Rule 3 of the system prompt now says that an option
    with no cost, or none known, has no number in `costMn`: it is left
    null, and the page shows no cost. It does not quote the words not to
    write; the 4B copies an example (item 41). "Free" in words was not
    asked for either: it is as much a claim.

    Once a draft is held, the answer was refused, but only after the model
    had finished: 86 s and 107 s more of the reader looking at a draft that
    had stopped. The service now stops the model as soon as the answer can
    only be refused (`ChatService.refusedAlready`): when a draft is held
    and what the model has finished writing fails the checks after the
    repairs the answer gets. What it has finished is the summary and the
    steps it closed and the options it went past (`AnswerDraft.settled`):
    nothing it writes next changes them. The repairs are those of the
    validator: a text at its limit cut back to its last sentence, a copy of
    the question or of the rules dropped, an option written twice dropped
    (`AnswerValidator.withoutCopies`). A figure in a text the answer will
    not keep stops nothing. Leaving the stream closes the request, and the
    model server stops writing. Only with `answer-limits`: held to the
    schema the reply is the answer and nothing follows it; on the other
    profiles the model may still call a tool, and what it wrote before is
    not the answer. A new round of the model's also clears what held the
    draft before.

    Asked "Согтуу жолоодоод баригдвал ямар шийтгэл авах вэ?" again on
    Ollama, the answer was served, HIGH, after 469 s, with no "0 төгрөг" and
    no draft held, so the stop was not needed. It is a poor answer: its
    summary says the same thing twice, its steps make little sense, it
    cites 14.7 part 5 twice, and its one option says an appeal costs
    "400,000 төгрөг". That is the fine `calculatePenalty` returned, written
    as the cost of something else: the validator checks where a figure
    comes from, not what the text says it is (item 33). The penalty block
    under it is right (400 units, 400,000 ₮, a year's licence, or 7–30
    days).

    The writing took 351 s for 1,067 tokens, 3 a second: the model was on
    the CPU, 0.12 of its 3.5 GiB on the card. The measurements of item 42
    had made Ollama load it again while other programs on the desktop held
    the card's memory, and Ollama puts on the card only what is free when
    it loads. Unloaded (`keep_alive: 0`) and loaded again it had 2.2 GiB
    there and wrote 12.5 tokens a second. `/api/ps` shows it (`size_vram`).

    Checked:
    - `AnswerDraftTest`: what is settled, a held round cleared by the next;
    - `AnswerLimitsFlowDbTest`: a stand-in that writes "0 төгрөг" as a cost
      and then 3,000 characters more, 20 ms a piece, is stopped after the
      option (504 characters, 0.4 s) and sends nothing more; a figure in a
      step with a tool's name in it, which the answer drops, stops nothing;
    - `ChatPromptTest`: the rule, without the words;
    - the whole suite: 220 tests.
44. **Another question got the reviewed answer, and few paraphrases got
    theirs.** The first reviewed answer was drafted for drunk driving
    (`REVIEWED_ANSWER_DRAFTS.md`), with ten other wordings, and tried as
    the chat weighs a question: bge-m3, served at 0.88. Of 12 paraphrases
    written after the wordings, 1 was served; of 17 other questions on the
    same subject, 1 was, "Согтуу хүнд машинаа жолоодуулбал ямар шийтгэлтэй
    вэ?" (letting a drunk person drive, Зөрчлийн тухай хууль 14.7.4, 100
    units), at 0.911, and given the driver's answer. Most paraphrases fell
    at 0.78–0.87, where the other questions fell too.

    Two ways of telling them apart were measured, on those and on a third
    round written before any score was seen (10 paraphrases, 10 other
    questions), against the question and its wordings:

    | | Paraphrases served (22) | Other questions served (27) | Time |
    |---|---|---|---|
    | bge-m3, 0.88 | 2 | 1 | at once |
    | Reranker bge-reranker-v2-m3, 0.99 | 14 | 3 | 2.6 s (CPU) |
    | Reranker, 0.95 | 15 | 8 | |
    | The 4B asked "the same thing?" | 8 | 1 | 1 s (GPU) |
    | The 4B asked "does this answer it?" | 5 | 2 | 1 s |
    | Both say yes | 3 | 0 | 2 s |

    The reranker scored letting a drunk person drive 1.000, its raw score
    above 12 of the 14 paraphrases it scored highest, and "no licence,
    sober" 1.000 against "no licence, drunk": it weighs whether a text bears
    on the question, not whether this answer answers it. It took 7 GB. The
    4B said "not the same" to plain paraphrases ("Согтууруулах ундаа
    хэрэглэсэн жолоочид ямар шийтгэл оноох вэ?", both prompts), and the two
    prompts disagreed on 17 of the 61 questions; "both say yes" had been
    picked on the first two rounds and served none of the third's ten.

    The reader knows which question they asked. So an answer is served
    unasked only at `app.faq.min-similarity` 0.93, above every other
    question measured; from `app.faq.offer-similarity` 0.75, with the same
    categories and numbers, its question is offered first (an `offer`
    event, «Хянагдсан хариулттай асуулт» above the answer being written),
    and the reader who takes it gets the reviewed answer at once
    (`POST /api/chat/reviewed`, which asks `FaqService.taken` whether it is
    still offered for that question), and the answer being written stops.
    The one who does not reads the model's. On these sets 19 of the 22
    paraphrases are offered and 1 is served unasked; 14 of the 27 other
    questions are offered, which their readers leave, and none is served.
    A reviewed answer taken is logged as `faq-taken:<id>`, with the
    question as asked: the wordings people use, for staff to add. The
    desk's tester says which answers a question would be offered.

    Checked:
    - `FaqDbTest`: served at 0.95, offered at 0.91 and taken, not offered
      at 0.7 nor for another category, nor taken once retired or by
      another id; with the embedding server down, consulting gives nothing
      and taking fails;
    - `ChatFlowDbTest`: the offer comes first, as id and question, and the
      model answers; taken, the answer comes with no model and is logged
      `faq-taken:77`; 404 for one not offered, 400 without an id, 503 with
      the embedding server down;
    - the citizen site's tests: taking stops the answer being written and
      shows the reviewed one under its own question; the offer stays under
      the model's answer and waits while another question is answered; one
      not given now says so, and one that failed is taken again, not asked
      again; the admin site's tester;
    - the whole suite: 223 tests; the citizen site 57, the admin site 27.
    Not tried on the running site: no reviewed answer is approved yet, and
    one needs a qa and an official account (the four-eyes rule).
45. **The drunk-driving answer of item 43 had three errors the checks let
    through.** It cited 14.7 part 5 twice; its option said an appeal costs
    "400,000 төгрөг", the fine `calculatePenalty` returned; and the 4B
    writes "5 хоног" for a window of five working days, which the duration
    check, comparing numbers only, passed. Until a reviewed answer is
    approved, most readers get the model's answer, so these are repaired
    rather than refused (`AnswerValidator`):
    - a provision cited twice, same chunk and part, is shown once, with a
      "why relevant" if either had one;
    - a count of days in digits that the tools return only as working days
      is said so ("5 хоногийн дотор" becomes "ажлын 5 өдрийн дотор"), and
      one they return only as calendar days loses "ажлын"; a number they
      return as both, or not at all, is left as written, and the second is
      refused as before;
    - a duration must also be of the unit the tool returned: "5 сар" is no
      longer the five days to appeal. Twelve months are a year and seven
      days a week;
    - an option's cost that names an amount is dropped, the option kept. No
      tool says what an option costs: the only amounts they return are the
      fines, which the service shows under the answer. An amount no tool
      returned is still refused, as anywhere in the prose.

    The draft shown while the model writes gets the same repairs, so
    "5 хоног" is not read and then corrected, and a cost with an amount is
    not shown and holds nothing back. The model's other words are checked
    as before: a fine written as the cost of something in an option's
    description still passes (item 33). A count of days written out in
    words is checked by its number and unit only: the 4B writes digits, and
    where it copies the law's words it copies "ажлын" with them.

    Checked:
    - `AnswerValidatorTest`: the costs of five options (the fine in digits,
      in units and in words dropped; "Зардалгүй" and a window kept); a
      provision cited twice; days said as the tools count them, in a
      sentence, at its start ("Ажлын"), with a case ending ("хоногт"
      "өдөрт"), and left alone when said so, when calendar days are, when
      both or neither were returned; five months and five weeks refused, in
      digits and in words, and a week and a year said either way passed;
    - `AnswerDraftTest`: the draft shows "ажлын 5 өдрийн" and the option
      without the fine as its cost, and is not held;
    - `NumberWordsTest`: each duration's unit;
    - the whole suite.
46. **Drunk driving asked in everyday words did not find 14.7 part 5.**
    People write that they had a beer, drank, were asked to blow; the law
    says "согтуурсан, мансуурсан үедээ тээврийн хэрэгсэл жолоодсон" and
    "шалгуулахаас зайлсхийсэн". Searched as typed, «Согтуугаар машин
    жолоодвол ямар торгууль ногдох вэ?» found 14.6 part 6 first (permitting
    a drunk driver onto the road) and 14.7 part 5 14th, and the phone
    question found 14.7 part 22 7th. A question that names an offence in
    everyday words is now searched in the law's words for it as well, and
    the two lists fused as the lexical arm would be (RRF, same weight;
    `LawWords`, `HybridRetriever.search`). An offence word starts the second
    search (drink, drugs, the breath test, the phone); "машин" and
    "үнэмлэх" only join one, since "тээврийн хэрэгсэл" alone finds nothing
    in particular and most questions have it.

    Where the drunk-driving provision came (14.7 part 5; 14.7 part 22 for
    the phone; Эрүүгийн хууль 27.10 part 5 counted as well for three
    questions: court, a second time, a licence already taken):

    | Questions | Among the first five, before | After | First, before | After |
    |---|---|---|---|---|
    | 30 to tune on: item 44's paraphrases of its first two rounds, the wordings above, q003, q033, q012 | 22 | 27 | 7 | 11 |
    | item 44's third round, 10 | 6 | 7 | 1 | 1 |
    | 12 written before any change | 6 | 10 | 2 | 2 |

    The benchmark, by article, searched as the chat searches (Latin letters
    spelled, a capital first): 55 answerable questions, R@1 30 and 31, R@5
    41 and 41; 16 procedural, R@1 9 and 9, R@5 12 and 13. Seven and one of
    them name an offence.

    The law's words for drink are 14.7 part 5.1's, with the driving. The
    first version had "согтуурсан үедээ" alone, and it put Эрүүгийн хууль
    16.2 (getting a child to drink), 6.4 and Зөрчлийн тухай хууль 5.1
    (drinking in public) among the first five for 21, 12 and 14 of the 52;
    with the driving, 5, 1 and 0. That change was made after the last two
    sets' results had been read, so they no longer stand apart from it.

    Not fixed by this: Эрүүгийн хууль 27.10 part 5 (driving drunk after the
    licence was taken) is written almost as 14.7 part 5 is, under the same
    heading, and comes first for more of the 52 now, 28 against 18; both are
    among the first five for 44 (36 before), and the model is shown both.
    Which fine is shown is that of the provision the answer cites first
    (item 41). Refusing the breath test is still found
    late or not at all (14th, beyond the 20th, 16th, 10th): fused, a
    provision only the law's words find comes after those both lists have.
    A question about a phone that is not at the wheel ("утсаар мэдэгдэх")
    is searched for 14.7 part 22 as well.

    Checked:
    - `LawWordsTest`: the offences, a context word alone, the particle
      "уу" not drink;
    - `HybridRetrieverTest`: what both searches found comes first, and a
      question that names no offence is searched once;
    - `ChatFlowDbTest`: the drunk-driving question's search, its law's words
      stubbed as 14.7 part 5;
    - the whole suite.
47. **An ordinary drunk driver's question found the crime first.**
    Эрүүгийн хууль 27.10 part 5 is driving drunk, or refusing the test, by
    "тээврийн хэрэгсэл жолоодох эрхээ хасуулсан хүн", someone whose
    licence was taken; apart from that it reads like Зөрчлийн тухай хууль
    14.7 part 5, and after item 46 it came first for 28 of the 52. The
    first two hits get their fine looked up (`ChatService.FOUND_FINES`),
    and the fine shown is the first cited provision's (item 41): from 2,700
    units, for someone who gets 400 under 14.7. Now such a provision comes
    after the others found unless the question says the licence was taken
    (хасуулсан, хасагдаад, хураалгасан, хасалттай) or that it is again
    (дахин, давтан, хоёр дахь, өмнө нь) (`ParticularCase`, in
    `HybridRetriever.search`). It is not left out: with five hits asked for
    it is the fifth, and the model still sees it. Its subject, "эрхээ
    хасуулсан хүн", is in no other chunk.

    Searched as the chat searches, five hits ("cpu"), on the 52:

    | | Before | After |
    |---|---|---|
    | 14.7 part 5 first | 12 | 33 |
    | 27.10 part 5 first | 28 | 0 (second for the two that say so) |
    | 27.10 part 5 among the five | 47 | 47, the fifth for 45 |
    | right provision first: 30 to tune on, item 44's third round, the 12 | 11, 1, 2 | 22, 7, 5 |
    | among the first five | 27, 7, 10 | 27, 7, 10 |

    The benchmark is unchanged (answerable R@1 31, R@5 41; procedural 9,
    13). The first version kept the order for any form of "хасуул", and
    three questions asking whether the licence would be taken ("хасуулах
    уу?", "хэдэн сараар хасуулдаг вэ?") still found the crime first or
    second: only the past counts now. One of the three is among the 12, so
    none of the 52 stands apart from this change.

    Not fixed by this: the order is decided by the query searched. The
    chat searches the question first, but a search the model words itself
    may drop "хасуулсан" and get the crime fifth. A provision for repeat
    offenders worded otherwise would not be noticed.

    Checked:
    - `ParticularCaseTest` (`PriorSanctionTest` then, item 48): the crime
      last and the others in order, kept where the question says taken or
      again, "хасуулах уу?" not counted, and the search putting it last of
      the hits asked for;
    - the whole suite.
48. **Through a red light did not find 14.7 part 23.** People write
    "улаан гэрлээр гарсан"; the law, "Жолооч гэрлэн, эсхүл зохицуулагчийн
    дохиог зөрчин замын хөдөлгөөнд оролцсон" (20 units). Searched as typed,
    "гэрэл" found a car's lights: 14.7 parts 14 (brakes and lamps), 16 (a
    vehicle fitted with forbidden sirens and lights), 41 (headlights).
    Three changes:
    - `LawWords`: a red light ("улаан гэр…", "улаанаар", "улаанд") or a
      signal broken ("дохио… зөрч…") is searched in part 23's words as
      well. Not the yellow or the green: what they allow is Дүрэм 8.9 and
      8.19's, asked more than fined.
    - The search in the law's words counts twice the question's
      (`HybridRetriever.LAW_WORDS_WEIGHT`). At the same weight, what the
      question's own words found came before what only the law's words
      did.
    - `PriorSanction` is now `ParticularCase`, with a second case: 14.7
      parts 16 and 17 (sirens; not giving way to a vehicle using them) come
      last unless the question names sirens, an ambulance, priority. They
      were first for the commonest wording, and part 16's 100 units were
      shown.

    On 10 wordings written to tune on, 6 written before any change, and 6
    about the light rules as a control; five hits, as the chat searches:

    | | Before | After |
    |---|---|---|
    | part 23 first: to tune on, held back | 0, 1 | 5, 2 |
    | part 23 among the first five: to tune on, held back | 3, 1 | 8, 3 |
    | control: a rule of Дүрэм 8 first, among the five | 4, 6 | 4, 6 |

    The weight helps the drunk-driving questions too (item 47's 52): the
    right provision first for 22, 7 and 5 of the three sets, now 25, 8 and
    8; among the first five 27, 7, 10, now 27, 9, 11. The benchmark:
    answerable R@1 31 → 33, R@5 41 → 42; procedural R@1 9 → 10, R@5 13.
    The weight was chosen from 1, 1.5 and 2 on all the sets' totals, and
    the six held back were read before the second case was added: none of
    them stands apart from this change now.

    Not fixed by this: three of the 22 light questions still find nothing
    of 14.7 ("Гэрэл улаан болсон хойно", "Улаан асаж байхад", a
    controller's "зогс" not obeyed), and for three part 14 (brakes and
    lamps) comes first, part 23 second.

    Checked:
    - `LawWordsTest`: red-light and signal wordings, not the yellow, the
      green, Улаанбаатар or a red car;
    - `HybridRetrieverTest`: what the law's words found second comes before
      what the question's found first;
    - `ParticularCaseTest`: the sirens last unless named, a rule that names
      such vehicles not a case, each case on its own;
    - the whole suite.
49. **The model is shown the law with its amounts hidden.** A fine is
    calculatePenalty's to give (rule 3); the law text the 4B was handed
    has one in every sanction, and it read them out: "тавин нэгжтэй" (14.7
    part 48, not looked up), "100 төгрөг" for part 16's 100 units. A
    question the reader asked five times was refused four times that way.
    What searchLaw and getArticle return to the model now has each amount's
    number replaced by "…", the unit left ("хүнийг … нэгжтэй тэнцэх
    хэмжээний төгрөгөөр торгоно"; `NumberWords.withoutAmounts`,
    `LawTools.forModel`). The page and a citation's quote are served from
    the law's own words (`LawTools.search`, the ledger), as before.
    Durations are left: a licence term read out of 27.10 part 5 ("гурван
    жил") was still refused.

    Checked:
    - `NumberWordsTest`: amounts in words, ranges, money in digits; not a
      part's number, not a duration;
    - `LawToolsTest`: the model's hits hidden, the page's and the ledger's
      as the law has them, cited the same;
    - `ChatFlowDbTest`: no amount in any hit the model is sent;
    - the whole suite.
50. **Another offence's fine was shown.** 14.7 part 23 had no row: the law
    prints "хорин нэгжтэй хэмжээний тэнцэх хэмжээний", and the parser looked
    for "нэгжтэй тэнцэх хэмжээний". Asked about a red light, the service
    looked up the fines of the other parts found, and the fine shown for
    part 23 was the last of them, part 14's 25 units (brakes). Two fixes:
    - `AnswerValidator.penaltyFor`: a part cited gets its own call, or one
      for its whole article, or none. When the provision cited first sets
      a fine that was not looked up, the next provision's is not shown
      either. A rule of Дүрэм, which sets none, is passed over as before.
    - `penalties.py` reads the law's two typos ("хэмжээний тэнцэх",
      "тэмцэх"): 14.7 part 23 (20 units) and 6.20 part 13 (300) have rows
      now. Loaded with `embed_load.py --skip-embed`: the corpus and the
      database held the same 2,675 chunks, so only the penalty and
      deadline rows were written again (2,426 → 2,428; none had been
      reviewed). The third part with "нэгжтэй" and no row, 3.4 part 2, is
      the law's general range, left out on purpose.

    Asked on Ollama, with all three items: of five questions, the
    signal, the camera and the yellow light were answered, with part 23's
    20 units for the first two. The commonest red-light wording was
    refused three times in three, within 6 seconds: handed the fines of
    parts 23 and 14, the 4B wrote "25 төгрөг", part 14's units as
    төгрөг. Answered, its prose was often poor: a phrase repeated a dozen
    times, the system prompt's example question as a summary.

    Checked:
    - `AnswerValidatorTest`: no other part's fine, nor the next
      provision's after one with its own; the fixtures that cited part 1
      for part 5's fine cite part 5;
    - `python penalties.py`: the two typos;
    - the whole suite.

Not fixed yet: on every profile but "cpu" `searchLaw` still hands back eight
hits of up to 1,200 characters (7,000 of a prompt's 11,400 tokens);
containers started from an older compose file keep their old port bindings
until recreated; the citizen site's help and privacy wording is a draft;
with the review gate on (the default) and no row signed off, Торгууль shows
the law's text and no amount, and the chat answers no fine; under
`max-concurrent` there is no limit on how many may wait. The validator
checks where an answer's words and figures come from, not whether they
answer the question: a wrong reading of a cited provision is served (item
33). Only the search with the question reads Latin letters (item 36): the
Дүрэм and Торгууль search fields do not, and a word the law does not have
gets the likeliest spelling, which may be wrong ("martsan" is read марцан,
not мартсан). The reviewed answers' thresholds rest on paraphrases
written for the test (items 37 and 44), not on real questions, and a meaning carried by a
word rather than a letter or a digit ("хоёр дахь удаа", a second time) is
not compared: write the other wordings, and try them with Турших. No
reviewed answer has been approved yet: the drunk-driving draft waits for a
qa and an official account. On Ollama the 4B's answers are
short now but often poor (item 39): its reading of Дүрэм 2.1 is garbled,
so the licence questions want a reviewed answer. Handed the
fine (item 41), the 4B still misreads it: it wrote "400 төгрөг" for 400
units, and "25 төгрөг" for a red light, the second fine it was handed
(item 50), and the answers were refused. A copy of the law in the answer
shows "…" where the amount is (item 49), and a phrase repeated many times
is served. A hit that shows several parts gets no
fine looked up. A question about refusing the breath test rarely finds
Зөрчлийн тухай хууль 14.7 part 5 or Эрүүгийн хууль 27.10 part 5 among the
first five (item 46). Some articles that an
amendment inserted are headed on the page without "дугаар зүйл"
("11.34.Мөнгөн зээлийн …", "10.14.Аялал жуулчлалын …"), and are read as
part of the article before them. Their parts are cited as that article's:
nine chunk ids end in "-2".

## Version notes

Checked against Maven Central and GitHub releases on 2026-09-03:

- Spring Boot `3.5.16`, Spring AI `1.1.8`. Spring AI 1.1.x supports Boot
  3.4/3.5; Boot 3.4 left OSS support mid-2026.
- Spring AI `2.0.1` is GA but requires Spring Boot 4 / Framework 7. That is a
  deliberate migration, not a version bump. Spring AI's tool-calling API has
  moved between minor versions, so if `@Tool` or `ChatClient.defaultTools()`
  doesn't compile after an upgrade, check the reference docs first.
- TEI `cpu-1.9` (latest release 1.9.3). Swap for a CUDA tag in production.
- vLLM serves `Qwen/Qwen3-8B`. There is no `Qwen3-8B-Instruct` on the Hub.
  Qwen3 thinks by default. `app.llm.disable-thinking=true` appends Qwen3's
  `/no_think` switch to the system prompt, and the parser strips everything up
  to the last `</think>` in case a server or model ignores it.

`vector(1024)` in `init.sql` must match your embedding model's dimension.
bge-m3 is 1024. Change the model, change the column, recreate the table.
