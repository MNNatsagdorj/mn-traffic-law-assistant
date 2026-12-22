# Collecting real questions (Phase 0, step 5)

Target: **150–300 real questions with verified article labels**, in
`questions_real.jsonl`. This is the only input the Phase 0 gate (step 7) can be
judged on. The synthetic set in `questions.jsonl` was written by someone who
already knew the answers, so legal vocabulary leaked into the wording and
retrieval scores are inflated on it.

## Sources, in priority order

| Source | Why first | What to ask for |
|---|---|---|
| Traffic police hotline / 126 call logs | Real wording, real distribution of topics | Verbatim question text, date, no caller identity |
| Mongolian driver groups on Facebook | Colloquial register, typos, mixed Latin/Cyrillic | Post text only, no names, no plate numbers |
| Driving school instructors | Know which questions recur; can label articles | 20–30 questions each plus the article they teach for it |

Strip personal data at collection time: names, phone numbers, plate numbers,
register numbers, exact locations. Хүний хувийн мэдээлэл хамгаалах тухай
хууль applies to the log the moment it is stored.

## Record format

One JSON object per line, same fields as `questions.jsonl` plus provenance:

```json
{"id": "r001",
 "q": "Улаан гэрлээр гарсан гэж камерт баригдаад мессеж ирлээ. Хэдэн төгрөгийн торгууль вэ?",
 "source": "hotline",
 "collected_at": "2026-09-10",
 "category": "torgooli",
 "register": "colloquial",
 "type": "fact",
 "expected_law": "zorchil",
 "expected_article": "14.7",
 "gold_verified": true,
 "labelled_by": "initials"}
```

- `source`: `hotline` | `facebook` | `instructor` | `other`
- `register`: `colloquial` | `legal` — most real questions are colloquial
- `type`: `fact` (a number, a rule) | `situational` (what do I do now) | `procedure`
- `expected_law`: one or more ids from `LAWS` in `fetch_legalinfo.py`, comma-separated
  (`zorchil`, `zorchil_shalgan`, `zamiin_ab`, `durem`, `eruugiin`, `daatgal`,
  `irgenii`, `avto_teever`, `avliga`, `irgenii_heregt`)
- `expected_article`: the article that answers it, or `null` when several do
- `gold_verified`: `true` only after a second person has read the article and agreed

## Labelling rule

The label is the article a traffic police officer would cite in reply, not the
article whose words match the question. Label from the law text on
legalinfo.mn, not from memory. When two people disagree, keep the question and
set `expected_article` to `null` with both candidates in a `note` field.

Keep questions the corpus cannot answer (out-of-scope, other laws): mark them
`"expected_law": null`. They are the test set for `escalateToHuman`.

## Running the gate

```bash
python eval_retrieval.py --corpus corpus.jsonl --questions questions_real.jsonl
```

Only rows with `expected_law` are scored. See step 7 in the README for the
thresholds.
