# COLLECTING_QUESTIONS — addendum

Send this as a short follow-up to anyone already collecting. It changes the
target mix, not the label schema, so nothing collected so far is wasted.

## What changed

The product is advice, not a fine lookup. It answers "this happened to me, what
do I do now, what are my options, what deadline is already running" — the fine
amount is one field in that answer, not the answer.

That changes which questions are worth collecting.

## Target mix

Aim for roughly this split across the 150–300 questions, using the existing
`type` field:

| type | target | what it looks like |
|---|---|---|
| `situational` | ~35% | "Осол гарлаа, нөгөө жолооч зугтсан. Одоо яах вэ?" |
| `procedure` | ~30% | "Гомдлыг хаана, хэдэн хоногийн дотор гаргах вэ?" |
| `fact` | ~20% | "Улаан гэрлээр гарвал торгууль хэд вэ?" |
| `multi_hop` | ~15% | "Даатгалгүй байж осол гаргасан. Нийт юу хүлээх вэ?" |

The seed set I was given is roughly half `fact`, which is the wrong shape for
this product. An eval set weighted toward fact lookups will tune retrieval for
the wrong thing: fact questions are answered by a single article, while
situational questions need two or three from different laws, and that is the
harder retrieval problem the system actually has to solve.

Do not discard `fact` questions already collected. Just stop prioritising them.

## Phrasings that signal the right questions

When searching groups or reading hotline logs, favour anything containing:

`яах вэ` · `хаана хандах вэ` · `хэдэн хоногт` · `хугацаа` ·
`эсэргүүцэж болох уу` · `гомдол гаргах` · `юу бүрдүүлэх` ·
`ямар бичиг баримт` · `хэн хариуцах вэ` · `дараа нь юу болох вэ`

Deprioritise questions that are purely `торгууль хэд вэ` with no situation
attached. There are many of them and they are the easy case.

## One extra field

Add `expected_deadline_kind` where the question involves a clock, using one of:
`appeal`, `pay_fine`, `notify_insurer`, `report_accident`, `register_vehicle`,
`submit_document`.

This lets the benchmark check whether the system surfaces the right deadline,
not just the right article. Leave it null when no deadline applies.

## The labelling rule that matters most

If the honest answer to a question is "it depends on facts a chatbot cannot
establish", label it `expected_behavior: escalate` rather than forcing an
article onto it. Those questions are not failures of the corpus — they are the
cases where the correct product behaviour is to hand off to a person, and the
eval set needs to contain them or the system will never be measured on knowing
when to stop.
