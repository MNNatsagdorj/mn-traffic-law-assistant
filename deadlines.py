"""
Extract procedural deadlines from Mongolian law text.

Higher stakes than penalties.py. A wrong fine amount costs someone money they
can dispute; a wrong appeal deadline costs them the right to dispute at all.
Same discipline applies: parsed value + source chunk + human verification gate,
nothing served until a named reviewer signs off.

Uses the same backward-walk technique that fixed the penalty parser — anchor on
the unit word, then collect only contiguous number-words behind it. A
fixed-width window picks up unrelated numerals from the same sentence.

Three traps this handles:

1. "ажлын өдөр" (working days) vs "хоног" (calendar days). Conflating them
   shifts a 5-day deadline by two days on a real calendar. Stored separately.

2. "долоо хоног" literally reads "seven days" but IS the Mongolian word for
   "week". Naive parsing of "хоёр долоо хоногийн дотор" (two weeks) yields
   2 and 7 and produces nonsense. Normalised to a sentinel before scanning.

3. Durations that are not deadlines. "нэг жил хүртэл хугацаагаар эрх хасах"
   is a licence suspension, not a filing window. Only spans marked by a
   deadline preposition (дотор / хугацаанд) are treated as deadlines.
"""

import re
import sys
import pathlib
from typing import List, Dict, Optional

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from penalties import UNITS, TENS, SCALES, words_to_int  # noqa: E402

ALL_NUM = set(UNITS) | set(TENS) | set(SCALES)

WORD_RE = re.compile(r"[А-Яа-яӨөҮүЁё]+")

# "долоо хоног" is a lexical unit meaning WEEK, not the number 7 + day.
WEEK_SENTINEL = "ДОЛООХОНОГ"
WEEK_RE = re.compile(r"долоо\s+хоног\w*", re.IGNORECASE)

# unit token (already normalised) -> canonical unit
UNIT_WORDS = {
    "хоног": "day", "хоногийн": "day", "хоногт": "day",
    "өдөр": "day", "өдрийн": "day", "өдөрт": "day", "хоногоос": "day",
    "сар": "month", "сарын": "month", "сард": "month",
    "жил": "year", "жилийн": "year", "жилд": "year",
    WEEK_SENTINEL.lower(): "week",
}

# Only these prepositions make a duration a DEADLINE rather than a sentence
# length or a validity period.
DEADLINE_MARKER = re.compile(
    r"^\s*(дотор|хугацаанд|хугацаандаа|дотоо?р)\b", re.IGNORECASE)

# Working-day qualifier
WORKING_RE = re.compile(r"\bажлын\b", re.IGNORECASE)

# The moment the clock starts running.
TRIGGERS = [
    (r"хүлээн\s+авснаас\s+хойш", "хүлээн авснаас хойш"),
    (r"мэдэгдсэнээс\s+хойш", "мэдэгдсэнээс хойш"),
    (r"танилцуулснаас\s+хойш", "танилцуулснаас хойш"),
    (r"оногдуулснаас\s+хойш", "оногдуулснаас хойш"),
    (r"гарснаас\s+хойш", "гарснаас хойш"),
    (r"шийдвэрлэснээс\s+хойш", "шийдвэрлэснээс хойш"),
    (r"бүртгүүлснээс\s+хойш", "бүртгүүлснээс хойш"),
    (r"өдрөөс\s+хойш", "өдрөөс хойш"),
]

# Any "...снаас/сноос хойш" phrase not in the list above, e.g. "тогтоосноос
# хойш". The verb itself becomes the label.
GENERIC_TRIGGER = re.compile(
    r"([А-Яа-яӨөҮүЁё]+(?:снаас|сноос|снээс|сэнээс|санаас|сөнөөс))\s+хойш",
    re.IGNORECASE)

# What action the deadline governs — and WHOSE deadline it is.
#
# Mongolian is verb-final, so the verb that the window applies to comes AFTER
# "дотор": "... хүлээн авснаас хойш ажлын 5 өдрийн дотор гомдол гаргаж болно".
# The verb decides the kind; the object may sit many tokens earlier in the
# sentence, so the object is looked for in the text before the window.
#
# The distinction that matters most is who must act. "Гомдлыг ... 5 өдрийн
# дотор шийдвэрлэнэ" is the authority's duty to decide; "... 5 өдрийн дотор
# гомдол гаргаж болно" is the citizen's window to file. Both mention гомдол
# and both say five working days. Only the second is an appeal deadline, and
# telling a person they have five days when it is the office that has five
# days is exactly the error this table exists to prevent.
AUTHORITY_VERBS = re.compile(
    r"шийдвэрлэ|хянан|хянаж|хянах|шилжүүл|танилцуул|бичгээр\s+үйлд|шалгаж|"
    r"шалгах|олгоно|олгох|хүргүүл|мэдэгдэнэ|"
    r"шийдвэр\w*\s+(?:[а-яөүё]+\s+){0,3}гарга",   # "дараах шийдвэрийн аль нэгийг гаргана"
    re.IGNORECASE)

# (kind, object pattern anywhere in the sentence or None, verb pattern in the
# HEAD of the action clause — up to the first comma / бөгөөд). First match
# wins. The head matters: "хянаж шийдвэрлэх бөгөөд ... гомдол гаргаж болно"
# is the authority's deadline, and the citizen's window comes later.
KIND_RULES = [
    ("appeal",           None,
                         r"гомдол\w*\s+гарга(?!гч)|давж\s+заалд|эсэргүүц"),
    # шийтгэврийг: the vowel drops, so match the stem. "шийдвэрийг ... сайн
    # дураар биелүүлнэ" is the voluntary-compliance window on a penalty
    # decision — the payment window as the law phrases it.
    ("pay_fine",         r"торгуул|шийтгэв|шийтгэл|шийдвэр",
                         r"\bтөл|биелүүл"),
    ("notify_insurer",   r"даатгагч|даатгал",
                         r"мэдэгд|мэдээл"),
    ("report_accident",  r"осол|ослын",
                         r"мэдэгд|мэдээл"),
    ("register_vehicle", None,
                         r"бүртгүүл|улсын\s+бүртгэлд"),
    ("submit_document",  r"баримт|материал|тайлбар|өргөдөл|хүсэлт",
                         r"ирүүл|гарга|өгө|хүргүүл|бүрдүүл"),
]

# A list item ("2.1. ... шийдвэрийг хүлээн авснаас хойш ажлын 5 өдрийн дотор;")
# has no verb of its own; the verb is in the list head, before the colon:
# "гомдлыг дараах хугацаанд бичгээр гаргана:". Looked for in the wider window,
# not just the current sentence.
LISTHEAD_APPEAL = re.compile(r"гомдл\w*\s+(?:[а-яөүё]+\s+){0,4}гарга", re.IGNORECASE)

# An appeal window whose appellant is an official is not the citizen's window.
# "прокурорын шийдвэрийг эрх бүхий албан тушаалтан эс зөвшөөрвөл ... ажлын 3
# өдрийн дотор ... гомдол гаргана" is three days for the OFFICER. Served under
# kind=appeal it would read as the citizen's deadline — the plausible-wrong
# case this table must not produce.
OFFICIAL_APPELLANT = re.compile(
    r"(албан\s+тушаалтан|прокурор|шүүгч|байцаагч|алба\s+хаагч)\s+эс\s+зөвшөөрвөл",
    re.IGNORECASE)


def _classify_kind(before: str, action: str, window: str = "") -> str:
    """`before` is the sentence text up to the deadline, `action` the clause
    after it (to the end of the sentence), `window` the wider text before it
    (for list heads)."""
    sentence = (before + " " + action).lower()
    head = re.split(r",|\bбөгөөд\b|\bбуюу\b", action.lower(), maxsplit=1)[0]
    authority = bool(AUTHORITY_VERBS.search(head))
    for kind, obj, verb in KIND_RULES:
        # submit_document is the loosest rule; an authority verb in the head
        # outranks it ("хүсэлт гаргаснаас хойш ... дотор шийдвэрийг гаргана").
        if kind == "submit_document" and authority:
            break
        if kind == "appeal" and OFFICIAL_APPELLANT.search(sentence):
            continue
        if re.search(verb, head) and (obj is None or re.search(obj, sentence)):
            return kind
    if authority:
        return "other"
    # Bare list item under an appeal-window list head.
    if not re.search(r"[А-Яа-яӨөҮүЁё]{3,}", head) \
            and LISTHEAD_APPEAL.search((window or before).lower()) \
            and not OFFICIAL_APPELLANT.search((window or before).lower()):
        return "appeal"
    return "other"


def _find_trigger(context: str) -> Optional[str]:
    for pat, label in TRIGGERS:
        if re.search(pat, context, re.IGNORECASE):
            return label
    g = GENERIC_TRIGGER.search(context)
    return f"{g.group(1).lower()} хойш" if g else None


def extract_deadlines(text: str) -> List[Dict]:
    """Return every deadline expressed in this article's text."""
    norm = WEEK_RE.sub(f" {WEEK_SENTINEL} ", text)
    out = []

    for m in re.finditer(r"[А-Яа-яӨөҮүЁё]+", norm):
        token = m.group(0)
        unit = UNIT_WORDS.get(token.lower())
        if unit is None:
            continue

        # Must be followed by a deadline preposition, or it is a duration of
        # some other kind (suspension, validity period, sentence length).
        after = norm[m.end():m.end() + 40]
        if not DEADLINE_MARKER.search(after):
            continue

        # Walk backwards over contiguous number-words only.
        before_tokens = WORD_RE.findall(norm[:m.start()])
        i = len(before_tokens) - 1
        num_tokens = []
        while i >= 0 and before_tokens[i].lower() in ALL_NUM:
            num_tokens.insert(0, before_tokens[i])
            i -= 1

        if num_tokens:
            value = words_to_int(" ".join(num_tokens))
        elif unit == "week":
            value = 1          # bare "долоо хоногийн дотор" = within one week
        else:
            # try a bare digit, e.g. "14 хоногийн дотор"
            digits = re.findall(r"(\d+)\s*$", norm[:m.start()])
            value = int(digits[0]) if digits else None
        if not value:
            continue

        # "ажлын" sits just before the number run.
        qualifier_window = " ".join(before_tokens[max(0, i - 3):i + 1])
        basis = "working" if WORKING_RE.search(qualifier_window) else "calendar"

        # Sentence before the window (object, trigger) and the clause after it
        # up to the sentence end (the verb the window applies to).
        window = norm[max(0, m.start() - 260):m.start()]
        before = re.split(r"(?<=[.;:])\s", window)[-1] if re.search(r"[.;:]\s", window) else window
        marker_end = m.end() + DEADLINE_MARKER.search(after).end()
        action = re.split(r"[.;]", norm[marker_end:marker_end + 160], maxsplit=1)[0]
        out.append({
            "kind": _classify_kind(before, action, window),
            "value": value,
            "unit": unit,
            "day_basis": basis if unit == "day" else "calendar",
            "trigger": _find_trigger(before),
            "raw": re.sub(r"\s+", " ",
                          norm[max(0, m.start() - 60):m.end() + 30]).strip(),
        })

    # de-duplicate identical extractions from overlapping windows
    seen, uniq = set(), []
    for d in out:
        key = (d["kind"], d["value"], d["unit"], d["day_basis"], d["trigger"])
        if key not in seen:
            seen.add(key)
            uniq.append(d)
    return uniq


def to_days(value: int, unit: str) -> Optional[int]:
    """Rough conversion for display ordering only. Never use for a legal
    deadline shown to a user: month arithmetic is calendar-dependent and
    working days need a holiday calendar."""
    return {"day": value, "week": value * 7,
            "month": None, "year": None}.get(unit)


if __name__ == "__main__":
    CASES = [
        ("appeal window",
         "Шийтгэврийг хүлээн авснаас хойш арван таван хоногийн дотор давж "
         "заалдах гомдол гаргаж болно.",
         [("appeal", 15, "day", "calendar", "хүлээн авснаас хойш")]),
        ("working days",
         "Гомдлыг ажлын таван өдрийн дотор шийдвэрлэнэ.",
         [("other", 5, "day", "working", None)]),
        ("week as lexical unit",
         "Хоёр долоо хоногийн дотор баримт бичгийг ирүүлнэ.",
         [("submit_document", 2, "week", "calendar", None)]),
        ("bare week",
         "Долоо хоногийн дотор даатгагчид мэдэгдэнэ.",
         [("notify_insurer", 1, "week", "calendar", None)]),
        # A licence suspension is not a filing deadline. Must yield nothing.
        ("suspension is not a deadline",
         "жолоодох эрхийг нэг жил хүртэл хугацаагаар хасаж хүнийг таван зуун "
         "нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         []),
        ("digits",
         "Торгуулийг мэдэгдсэнээс хойш 30 хоногийн дотор төлнө.",
         [("pay_fine", 30, "day", "calendar", "мэдэгдсэнээс хойш")]),
        ("month",
         "Тээврийн хэрэгслийг худалдан авснаас хойш нэг сарын дотор "
         "улсын бүртгэлд бүртгүүлнэ.",
         [("register_vehicle", 1, "month", "calendar", "авснаас хойш")]),
        # Whose deadline: the citizen's window to FILE is an appeal deadline...
        ("citizen files",
         "Шийдвэрийг эс зөвшөөрвөл шийдвэрийг хүлээн авснаас хойш ажлын 5 өдрийн "
         "дотор тухайн нэгжийн дээд шатны албан тушаалтанд гомдол гаргаж болно.",
         [("appeal", 5, "day", "working", "хүлээн авснаас хойш")]),
        # ...the authority's duty to DECIDE the same complaint is not.
        ("authority decides",
         "Гомдлыг хүлээн авснаас хойш ажлын 5 өдрийн дотор хянан шийдвэрлэж, "
         "шийдвэрийг гомдол гаргагчид мэдэгдэнэ.",
         [("other", 5, "day", "working", "хүлээн авснаас хойш")]),
        # Voluntary compliance window on a шийтгэвэр = the fine's payment window.
        ("voluntary payment",
         "Шийтгэврийг зөрчил үйлдсэн хүн, хуулийн этгээд хүлээн авснаас хойш "
         "15 хоногийн дотор сайн дураар биелүүлнэ.",
         [("pay_fine", 15, "day", "calendar", "хүлээн авснаас хойш")]),
        # Same rule as phrased in 7.5: the object is the official's decision.
        ("voluntary compliance",
         "Эрх бүхий албан тушаалтны шийдвэрийг зөрчил үйлдсэн хүн, хуулийн "
         "этгээд хүлээн авснаас хойш 15 хоногийн дотор сайн дураар биелүүлнэ.",
         [("pay_fine", 15, "day", "calendar", "хүлээн авснаас хойш")]),
        # An insurer's payout duty is neither the citizen's fine nor a filing.
        ("insurer payout",
         "Нөхөн төлбөрийн хэмжээг тогтоосноос хойш ажлын 10 өдрийн дотор нөхөн "
         "төлбөрийг хохирогчид олгоно.",
         [("other", 10, "day", "working", "тогтоосноос хойш")]),
        # Real text of Зөрчил шалган шийдвэрлэх 2.2(2): the OFFICER's window to
        # appeal the prosecutor. Not the citizen's; must not be kind=appeal.
        ("official appellant",
         "2.Зөрчлийн хэрэг бүртгэлтийн явцад гаргасан прокурорын шийдвэрийг эрх "
         "бүхий албан тушаалтан эс зөвшөөрвөл шийдвэрийг гарснаас хойш ажлын 3 "
         "өдрийн дотор тухайн нэгжийн дээд шатны прокурорт гомдол гаргана.",
         [("other", 3, "day", "working", "гарснаас хойш")]),
        # Real text of 1.12(2): the citizen's windows are list items after a
        # colon, with the verb in the list head.
        ("list under appeal head",
         "2.Оролцогч энэ зүйлийн 1 дэх хэсэгт заасан гомдлыг дараах хугацаанд "
         "бичгээр гаргана: 2.1.энэ хуулийн 6.5, 6.11 дүгээр зүйлд заасан "
         "шийдвэрт тухайн шийдвэрийг хүлээн авснаас хойш ажлын 5 өдрийн дотор; "
         "2.2.бусад шийдвэрт ажлын 3 өдрийн дотор.",
         [("appeal", 5, "day", "working", "хүлээн авснаас хойш"),
          ("appeal", 3, "day", "working", None)]),
    ]

    failed = 0
    for name, text, want in CASES:
        got = [(d["kind"], d["value"], d["unit"], d["day_basis"], d["trigger"])
               for d in extract_deadlines(text)]
        ok = got == want
        failed += 0 if ok else 1
        print(f"{'PASS' if ok else 'FAIL'}  {name:28s} {got}")
    print("all deadline tests passed" if not failed else f"FAILURES: {failed}")
