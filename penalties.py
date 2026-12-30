"""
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

# Anchor on the fixed legal formula. The number words are found by walking
# BACKWARDS from here, not by a fixed-width regex window — a window swallows
# unrelated numerals such as the "нэг" in "нэг жил хүртэл хугацаагаар хасаж"
# (a one-year licence suspension) and silently inflates the fine.
#
# Two of the law's own typos are read as the formula: "нэгжтэй хэмжээний тэнцэх
# хэмжээний" (Зөрчлийн тухай хууль 14.7 part 23, a red light) and "нэгжтэй
# тэмцэх хэмжээний" (6.20 part 13). Neither part had a row, and for 14.7 part
# 23 another part's fine was shown (README item 50).
ANCHOR_RE = re.compile(
    r"нэгжтэй\s+(?:хэмж[эе][эе]ний\s+)?т[эе][нм]ц[эе]х\s+хэмж[эе][эе]ний\s+т[өo]гр[өo]г",
    re.IGNORECASE)

WORD_RE = re.compile(r"[А-Яа-яӨөҮүЁё]+")

ALL_NUM = set(UNITS) | set(TENS) | set(SCALES)

# Licence deprivation travels with the fine in the same sanction sentence:
#   "... тээврийн хэрэгсэл жолоодох эрхийг нэг жилийн хугацаагаар хасаж хүнийг
#    дөрвөн зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно."
# The corpus has four shapes: a fixed term ("нэг жилийн"), an upper bound
# ("хоёр жил хүртэл"), a range ("зургаан сараас хоёр жил хүртэл") and no term
# at all ("жолоодох эрхийг хасаж"). For the person it is often the heavier
# half of the sanction, so it is stored next to the fine, not left in prose.
LICENCE_RE = re.compile(
    r"жолоодох\s+эрх(?:ийг|ыг)?\s+"
    r"(?:(?P<term>(?:[а-яөүё]+\s+){1,8}?)хугацаагаар\s+)?хас",
    re.IGNORECASE)

# Where a sanction sentence (or list item) ends. "14.7" and "5.3." are not
# boundaries: only a full stop followed by whitespace or end of text is.
BOUNDARY_RE = re.compile(r";|\.(?=\s|$)")


def licence_term(term: Optional[str]):
    """'нэг жилийн' -> (12, 12); 'хоёр жил хүртэл' -> (None, 24);
    'зургаан сараас хоёр жил хүртэл' -> (6, 24); None -> (None, None)."""
    if not term:
        return None, None
    months, pending = [], []
    for raw in term.lower().split():
        tok = raw.strip(",.;:")
        if tok in ALL_NUM:
            pending.append(tok)
        elif tok.startswith(("жил", "сар")) and pending:
            n = words_to_int(" ".join(pending))
            if n:
                months.append(n * (12 if tok.startswith("жил") else 1))
            pending = []
    if not months:
        return None, None
    if len(months) == 1:
        return (None, months[0]) if "хүртэл" in term.lower() else (months[0], months[0])
    return months[0], months[-1]


def licence_in(span: str):
    """(deprived, months_min, months_max) for one sanction span."""
    m = LICENCE_RE.search(span)
    if not m:
        return False, None, None
    lo, hi = licence_term(m.group("term"))
    return True, lo, hi


# Detention is the other non-monetary sanction, and in Зөрчлийн тухай хууль
# it is the alternative to the fine: "... торгох, эсхүл долоогоос гуч хоногийн
# хугацаагаар баривчлах". The lower bound is a number-word in the ablative
# ("долоогоос" = from seven), sometimes followed by "хоногоос".
ABLATIVE = {"нэгээс": "нэг", "хоёроос": "хоёр", "гурваас": "гурав",
            "дөрвөөс": "дөрөв", "таваас": "тав", "зургаагаас": "зургаа",
            "долоогоос": "долоо", "наймаас": "найм", "есөөс": "ес",
            "арваас": "арав", "хориос": "хорь", "гучаас": "гуч"}
_NUMS = "|".join(sorted(ALL_NUM, key=len, reverse=True))
# Both bounds are number-words only: anchoring on any word let "эсхүл" open
# the match, and "долоо хоногоос гуч" read as 7 + 30.
DETENTION_RE = re.compile(
    rf"(?<![а-яөүё])(?:(?P<abl>{'|'.join(ABLATIVE)})|(?P<lo>{_NUMS})\s+хоногоос)\s+"
    rf"(?P<hi>(?:(?:{_NUMS})\s+)*?(?:{_NUMS}))\s+"
    r"хоногийн\s+хугацаагаар\s+баривчла", re.IGNORECASE)


def detention_in(span: str):
    """(days_min, days_max) for one sanction span, or (None, None)."""
    m = DETENTION_RE.search(span)
    if not m:
        return None, None
    lo = words_to_int(ABLATIVE[m.group("abl").lower()] if m.group("abl")
                      else m.group("lo"))
    hi = words_to_int(m.group("hi"))
    if hi is None:
        return None, None
    return lo, hi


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
    """Pull every (subject, unit_count) penalty pair out of one article's text,
    with the licence deprivation that shares its sanction sentence."""
    out = []
    prev_end = 0
    for m in ANCHOR_RE.finditer(article_text):
        # The sanction span runs from the previous boundary (or the previous
        # fine, so "хүнийг ..., хуулийн этгээдийг ..." do not share a prefix)
        # to the end of the sentence.
        left = max([prev_end] + [b.end() for b in BOUNDARY_RE.finditer(article_text, 0, m.start())])
        nxt = BOUNDARY_RE.search(article_text, m.end())
        span = article_text[left:nxt.start() if nxt else len(article_text)]
        prev_end = m.end()
        tokens = WORD_RE.findall(article_text[:m.start()])

        # Walk backwards collecting ONLY contiguous number-words. Stop at the
        # first non-number token: that boundary is what keeps "нэг жил" out.
        i = len(tokens) - 1
        num_tokens = []
        while i >= 0 and tokens[i].lower() in ALL_NUM:
            num_tokens.insert(0, tokens[i])
            i -= 1
        if not num_tokens:
            continue
        units = words_to_int(" ".join(num_tokens))
        if not units:
            continue

        # The subject word sits immediately before the number run. When the
        # window holds more than one subject ("хүнийг ... төгрөгөөр, хуулийн
        # этгээдийг ..."), the one closest to the number run wins — pattern
        # order must not decide it.
        window = " ".join(tokens[max(0, i - 6):i + 1]).lower()
        subject, best_pos = "unknown", -1
        for pat, label in SUBJECT_PATTERNS:
            for sm in re.finditer(pat, window):
                if sm.start() > best_pos:
                    subject, best_pos = label, sm.start()

        # A company holds no driving licence and cannot be detained: never
        # attach either to it.
        person = subject != "legal_entity"
        deprived, lo, hi = licence_in(span) if person else (False, None, None)
        det_lo, det_hi = detention_in(span) if person else (None, None)

        out.append({
            "subject": subject,
            "unit_count": units,
            "licence_deprived": deprived,
            "licence_months_min": lo,
            "licence_months_max": hi,
            "detention_days_min": det_lo,
            "detention_days_max": det_hi,
            "raw": " ".join(num_tokens) + " " + m.group(0),
        })
    return out


def to_mnt(unit_count: int, mnt_per_unit: int) -> int:
    """Convert unit count to MNT. mnt_per_unit MUST come from config, not code."""
    return unit_count * mnt_per_unit


if __name__ == "__main__":
    CASES = [
        # The "нэг жил хүртэл хугацаагаар хасаж" prefix is a licence suspension,
        # not part of the fine. A fixed-width regex window reads this as 600.
        ("суспензи",
         "жолоодох эрхийг нэг жил хүртэл хугацаагаар хасаж хүнийг таван зуун "
         "нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 500)]),
        ("хоёр субьект",
         "хүнийг арван таван нэгжтэй тэнцэх хэмжээний төгрөгөөр, хуулийн "
         "этгээдийг нэг зуун тавин нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 15), ("legal_entity", 150)]),
        ("мянга",
         "хуулийн этгээдийг нэг мянга таван зуун нэгжтэй тэнцэх хэмжээний "
         "төгрөгөөр торгоно.",
         [("legal_entity", 1500)]),
        # "долоогоос гуч хоногийн" is a detention period, also not the fine.
        ("хоног",
         "долоогоос гуч хоногийн хугацаагаар баривчлах, эсхүл хүнийг хорин "
         "нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 20)]),
        ("хорин мянга",
         "хүнийг хорин мянган нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 20000)]),
        # Both subjects fall inside the lookback window of the second amount.
        # The nearer one ("хуулийн этгээдийг") must win, not the first pattern.
        ("ойрын субьект",
         "хүнийг тавин нэгжтэй тэнцэх хэмжээний төгрөгөөр, хуулийн этгээдийг "
         "таван зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 50), ("legal_entity", 500)]),
        # "арваас хорин мянган торгуулийн нэгжтэй" is the statutory RANGE in
        # article 3.4, not a fine: "торгуулийн" breaks the number run.
        ("хүрээ биш",
         "торгох шийтгэлийн хэмжээ нь хүнд арваас хорин мянган торгуулийн "
         "нэгжтэй тэнцэх хэмжээний төгрөг байна.",
         []),
        # The law's typos, as printed: 14.7 part 23 and 6.20 part 13.
        ("үг солигдсон",
         "23.Жолооч гэрлэн, эсхүл зохицуулагчийн дохиог зөрчин замын хөдөлгөөнд "
         "оролцсон бол хүнийг хорин нэгжтэй хэмжээний тэнцэх хэмжээний төгрөгөөр "
         "торгоно.",
         [("individual", 20)]),
        ("тэмцэх",
         "эрүүгийн хариуцлага хүлээлгэхгүйгээр бол хүнийг гурван зуун нэгжтэй "
         "тэмцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 300)]),
    ]
    failed = 0
    for name, text, want in CASES:
        got = [(p["subject"], p["unit_count"]) for p in extract_penalties(text)]
        status = "PASS" if got == want else "FAIL"
        if got != want:
            failed += 1
        print(f"{status}  {name:14s} {got}")
    assert words_to_int("нэг мянга таван зуун") == 1500
    assert words_to_int("арван таван") == 15

    # Licence deprivation: (subject, units, deprived, months_min, months_max)
    LICENCE_CASES = [
        # Real wording, Зөрчлийн тухай хууль 14.7 part 5.3: fixed one-year term.
        ("нэг жилийн",
         "5.3.согтуурсан, мансуурсан эсэхийг зохих журмын дагуу шалгуулахаас "
         "зайлсхийсэн бол тээврийн хэрэгсэл жолоодох эрхийг нэг жилийн хугацаагаар "
         "хасаж дөрвөн зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("unknown", 400, True, 12, 12)]),
        ("хүртэл",
         "жолоодох эрхийг хоёр жил хүртэл хугацаагаар хасаж хүнийг таван зуун "
         "нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 500, True, None, 24)]),
        ("сараас жил хүртэл",
         "жолоодох эрхийг зургаан сараас хоёр жил хүртэл хугацаагаар хасаж хүнийг "
         "хоёр зуун нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 200, True, 6, 24)]),
        ("хугацаагүй",
         "тээврийн хэрэгсэл жолоодох эрхийг хасаж хүнийг нэг зуун нэгжтэй тэнцэх "
         "хэмжээний төгрөгөөр торгоно.",
         [("individual", 100, True, None, None)]),
        # The company in the same sentence never gets the licence.
        ("хуулийн этгээд",
         "жолоодох эрхийг гурван сарын хугацаагаар хасаж хүнийг тавин нэгжтэй "
         "тэнцэх хэмжээний төгрөгөөр, хуулийн этгээдийг таван зуун нэгжтэй тэнцэх "
         "хэмжээний төгрөгөөр торгоно.",
         [("individual", 50, True, 3, 3), ("legal_entity", 500, False, None, None)]),
        # A previous list item's deprivation must not leak into the next fine.
        ("өмнөх зүйл",
         "4.Жолооч жолоодох эрхийг нэг жилийн хугацаагаар хасаж хүнийг дөрвөн зуун "
         "нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.\n"
         "6.Хурд хэтрүүлсэн бол хүнийг хорин таван нэгжтэй тэнцэх хэмжээний "
         "төгрөгөөр торгоно.",
         [("individual", 400, True, 12, 12), ("individual", 25, False, None, None)]),
    ]
    for name, text, want in LICENCE_CASES:
        got = [(p["subject"], p["unit_count"], p["licence_deprived"],
                p["licence_months_min"], p["licence_months_max"])
               for p in extract_penalties(text)]
        status = "PASS" if got == want else "FAIL"
        if got != want:
            failed += 1
        print(f"{status}  {name:14s} {got}")

    # Detention: (subject, units, days_min, days_max)
    DETENTION_CASES = [
        # Real wording, 14.7 part 5.3: fine + licence, or detention.
        ("баривчлах",
         "жолоодох эрхийг нэг жилийн хугацаагаар хасаж дөрвөн зуун нэгжтэй тэнцэх "
         "хэмжээний төгрөгөөр торгох, эсхүл долоогоос гуч хоногийн хугацаагаар "
         "баривчлах шийтгэл оногдуулна.",
         [("unknown", 400, 7, 30)]),
        ("хоногоос",
         "хүнийг хорин нэгжтэй тэнцэх хэмжээний төгрөгөөр торгох, эсхүл долоо "
         "хоногоос гуч хоногийн хугацаагаар баривчлах шийтгэл оногдуулна.",
         [("individual", 20, 7, 30)]),
        ("баривчлахгүй",
         "хүнийг хорин нэгжтэй тэнцэх хэмжээний төгрөгөөр торгоно.",
         [("individual", 20, None, None)]),
    ]
    for name, text, want in DETENTION_CASES:
        got = [(p["subject"], p["unit_count"], p["detention_days_min"],
                p["detention_days_max"]) for p in extract_penalties(text)]
        status = "PASS" if got == want else "FAIL"
        if got != want:
            failed += 1
        print(f"{status}  {name:14s} {got}")
    print("FAILURES: %d" % failed if failed else "all penalty tests passed")
