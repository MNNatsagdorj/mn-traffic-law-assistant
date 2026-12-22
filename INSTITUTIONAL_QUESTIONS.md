> **Conflict, 2026-09-03.** A second set of answers arrived later the same day
> with `003_review.sql` and the review desk (`new.zip`): branding **approved**,
> **a police official will do the legal sign-off**; data residency unchanged.
> That contradicts decisions 2 and 3 below. The code implements both and
> selects with `app.review.gate` / `app.branding.official` in `application.yml`,
> The review gate defaults to on (silence is the safe failure); branding
> defaults to independent (a wrong claim of police authority is not). Open the
> actual email reply — both derived files may be misreadings — and delete the
> wrong set. See README, "Institutional answers — two versions, one switch".

# Institutional decisions (Phase 0, step 6) — answered 2026-09-03

| # | Question | Decision | What it changed |
|---|---|---|---|
| 1 | Data residency | **Yes, data stays in Mongolia.** | Generation is locked to the self-hosted `llm` service. `LLM_BASE_URL` may only point at another on-prem server. No hosted model, not even in development. |
| 2 | Branding | **No official police branding.** Launch as an independent information tool with a disclaimer. | Product name drops "цагдаа". Every answer carries the disclaimer below (`LawTools.DISCLAIMER_MN`). Reading ungrounded answers in `qa_log` is an internal cadence, not a compliance duty. |
| 3 | Penalty review | **No human verifier.** The assistant estimates what the fine would likely be. | `calculatePenalty` serves parsed rows as they are and the answer labels them an estimate. `verified_by` is optional bookkeeping, not a gate. Amounts still come only from the `penalty` table, never from model arithmetic. |

Disclaimer shown under every answer and quoted in the system prompt:

> Энэ үйлчилгээ нь Цагдаагийн байгууллагын албан ёсны үйлчилгээ биш бөгөөд
> хуулийн зөвлөгөө өгөхгүй. Торгуулийн хэмжээ нь хуулийн эх бичвэрт үндэслэсэн
> тооцоолол бөгөөд эцсийн шийдвэрийг эрх бүхий албан тушаалтан, эсхүл шүүх
> гаргана. Албан ёсны мэдээллийг замын цагдаагийн байгууллагаас лавлана уу.

Open follow-ups these decisions leave behind:

- Decision 1 means Phase 1 cannot test generation until a GPU box exists.
- Decision 3 moves the risk from "wrong amount reaches a citizen" to "wrong
  amount reaches a citizen labelled as an estimate". The parser
  (`penalties.py`) is now the thing to keep testing; spot-check it after every
  reload, and keep the `unknown`-subject fallback in `calculatePenalty` in
  mind when reading `qa_log`.
- `config.mnt_per_unit` still needs a re-check after 2026-11-01. With no
  named reviewer that is the team's own calendar entry.

---

## Original questions (as sent)


Each answer changes the architecture. They need a decision from the police side,
not from the engineering side, and they take weeks to get, so send them now.

## 1. Data residency — must the data stay in Mongolia?

**Асуулт:** Иргэдийн асуулт, хариулт болон лог мэдээлэл Монгол Улсын нутаг
дэвсгэрт байрлах серверт л хадгалагдах ёстой юу? Гадаад улсын үүлэн үйлчилгээ
(OpenAI, Anthropic, Google гэх мэт)-ээр асуултыг дамжуулан боловсруулахыг
зөвшөөрөх үү?

**What changes:**
- *Yes, must stay:* generation is locked to the self-hosted `llm` service
  (vLLM + Qwen3-8B on a local GPU). Mongolian output quality is capped by what
  an 8B open model can do; budget for a GPU box and for prompt engineering time.
- *No:* Phase 1 can use a hosted model via `LLM_BASE_URL` and the same code,
  and retrieval quality and generation quality can be debugged separately.

## 2. Branding — who signs off on a police-branded service?

**Асуулт:** Энэ үйлчилгээг "Замын цагдаагийн мэдээллийн туслах" нэрээр, Цагдаагийн
байгууллагын нэр, лого ашиглан олон нийтэд гаргахад хэн албан ёсоор зөвшөөрөл
өгөх вэ? Ямар бичиг баримт, шат дамжлага шаардлагатай вэ?

**What changes:**
- With official branding, every answer is a statement attributable to the
  police. The refusal thresholds, the `escalateToHuman` wording, and the audit
  log (`qa_log`) become compliance artefacts, and someone must own reviewing
  ungrounded answers weekly.
- Without it, the service can launch as an independent information tool with a
  disclaimer, and the review cadence is an internal choice.

## 3. Penalty review — who verifies the fine amounts?

**Асуулт:** `penalty` хүснэгтийн мөр бүрийг (зүйл, заалт, субьект, нэгжийн тоо)
хуулийн эх бичвэртэй тулгаж баталгаажуулах үүрэгтэй хүн хэн байх вэ? Хууль
өөрчлөгдөх бүрд (жишээ нь 2026-11-01-нээс хүчин төгөлдөр болох Зөрчлийн тухай
хуулийн 3.4-ийн өөрчлөлт) дахин баталгаажуулах ажлыг хэн хариуцах вэ?

**What changes:**
- The calculator serves nothing until rows carry `verified_by`. Without a
  named reviewer the chatbot can never state a fine, and the most-asked
  question category ("хэдэн төгрөгийн торгууль вэ") gets a refusal.
- The reviewer also owns `config.mnt_per_unit` and the re-check date.

## How to send

Send all three together with a one-line summary of the product. Ask for a
named person for questions 2 and 3, not a department.
