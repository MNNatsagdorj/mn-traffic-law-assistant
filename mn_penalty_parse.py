"""
SUPERSEDED — do not use. `penalties.py` replaces this module, and embed_load.py
imports that one. The fixed-width regex window below misreads
"нэг жил хүртэл ... таван зуун нэгж" as 600 units instead of 500, because it
swallows the "нэг" belonging to the licence-suspension clause.

Parse Mongolian fine amounts out of Зөрчлийн тухай хууль article text.

Why this exists: fines in the law are NOT written as digits. They are written as
spelled-out Mongolian number-words multiplied by a unit ("нэгж"), e.g.

    "хүнийг арван таван нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно"   -> 15 units
    "хуулийн этгээдийг нэг мянга таван зуун нэгжтэй ..."               -> 1500 units

Store the UNIT COUNT in your database, never a MNT figure. Keep MNT-per-unit in
config so a statutory change to the unit value does not require re-ingesting the
corpus. Never let the LLM read the amount out of prose or do this arithmetic.
"""

import re
from typing import List, Dict, Optional

UNITS = {
    "нэг": 1, "нэгэн": 1,
    "хоёр": 2, "хоёун": 2,
    "гурав": 3, "гурван": 3,
    "дөрөв": 4, "дөрвөн": 4,
    "тав": 5, "таван": 5,
    "зургаа": 6, "зургаан": 6,
    "долоо": 7, "долоон": 7,
    "найм": 8, "найман": 8,
    "ес": 9, "есөн": 9,
}

TENS = {
    "арав": 10, "арван": 10,
    "хорь": 20, "хорин": 20,
    "гуч": 30, "гучин": 30,
    "дөч": 40, "дөчин": 40,
    "тавь": 50, "тавин": 50,
    "жар": 60, "жаран": 60,
    "дал": 70, "далан": 70,
    "ная": 80, "наян": 80,
    "ер": 90, "ерэн": 90,
}

SCALES = {
    "зуу": 100, "зуун": 100,
    "мянга": 1000, "мянган": 1000,
    "сая": 1_000_000,
}

# "хүнийг ... торгоно" vs "хуулийн этгээдийг ... торгоно"
SUBJECT_PATTERNS = [
    (r"х[үу]ний[гг]?", "individual"),
    (r"хуулийн\s+этгээдийг", "legal_entity"),
    (r"з[өo]вш[өo][өo]р[өo]л\s+эзэмшигчийг", "permit_holder"),
]

AMOUNT_RE = re.compile(
    r"((?:[а-яөүёА-ЯӨҮЁ]+\s+){1,8}?)нэгжтэй\s+тэнц[эе]х\s+хэмж[эе][эе]ний\s+т[өo]гр[өo]г",
    re.IGNORECASE,
)


def words_to_int(phrase: str) -> Optional[int]:
    """Convert a Mongolian spelled-out number phrase to an integer.

    >>> words_to_int("арван таван")
    15
    >>> words_to_int("нэг мянга таван зуун")
    1500
    >>> words_to_int("хорин мянган")
    20000
    >>> words_to_int("гурван зуун")
    300
    """
    total, current, seen = 0, 0, False
    for raw in phrase.lower().split():
        tok = raw.strip(",.;:")
        if tok in UNITS:
            current += UNITS[tok]
            seen = True
        elif tok in TENS:
            current += TENS[tok]
            seen = True
        elif tok in SCALES:
            current = (current or 1) * SCALES[tok]
            total += current
            current = 0
            seen = True
        # unknown tokens are ignored: the regex window may include filler words
    if not seen:
        return None
    return total + current


def extract_penalties(article_text: str) -> List[Dict]:
    """Pull every (subject, unit_count) penalty pair out of one article's text."""
    out = []
    for m in AMOUNT_RE.finditer(article_text):
        units = words_to_int(m.group(1))
        if units is None or units == 0:
            continue
        # The subject ("хүнийг" / "хуулийн этгээдийг") normally sits INSIDE the
        # captured phrase, immediately before the number words. Search there
        # first, then fall back to a short lookback for split clauses.
        subject = "unknown"
        for scope in (m.group(1).lower(),
                      article_text[max(0, m.start() - 40):m.start()].lower()):
            for pat, label in SUBJECT_PATTERNS:
                if re.search(pat, scope):
                    subject = label
                    break
            if subject != "unknown":
                break
        out.append({
            "subject": subject,
            "unit_count": units,
            "raw": m.group(0)[:80],
        })
    return out


def to_mnt(unit_count: int, mnt_per_unit: int) -> int:
    """Convert unit count to MNT. mnt_per_unit MUST come from config, not code."""
    return unit_count * mnt_per_unit


if __name__ == "__main__":
    sample = (
        "1.Тээвэрлэгч хуульд заасан үүргээ биелүүлээгүй нь эрүүгийн хариуцлага "
        "хүлээлгэхээргүй бол хүнийг арван таван нэгжтэй тэнцэх хэмжээний төгрөгөөр, "
        "хуулийн этгээдийг нэг зуун тавин нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно."
    )
    for p in extract_penalties(sample):
        print(p)

    assert words_to_int("арван таван") == 15
    assert words_to_int("нэг мянга таван зуун") == 1500
    assert words_to_int("хорин мянган") == 20000
    assert words_to_int("нэг зуун тавин") == 150
    assert words_to_int("гурван зуун") == 300
    print("number-word tests passed")
