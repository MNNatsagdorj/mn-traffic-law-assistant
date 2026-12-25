"""
Ingest legalinfo.mn law pages into article-level chunks.

Run this ONCE offline, write chunks.jsonl, load into Postgres. Do not scrape at
query time.

Four things this handles that a generic splitter will not:

1. Article-boundary chunking. Legal text is hierarchically numbered
   (14 дүгээр бүлэг > 14.7 дугаар зүйл > 5 дахь хэсэг). A fixed 512-token
   window slices a penalty in half and you can never recover it. Chunk on
   зүйл, keep хэсэг as sub-chunks when an article is long.

2. Amendment annotation stripping. legalinfo.mn pages are dense with
   "/Энэ хэсгийг 2020 оны 01 дүгээр сарын 10-ны өдрийн хуулиар нэмсэн./"
   These are near-identical boilerplate repeated thousands of times. Left in,
   they dominate the embedding and destroy retrieval. Pull them into metadata,
   strip from the embedded text.

3. Duplicated case blocks. Some pages render an ALL-CAPS copy of the text
   followed by a properly-cased copy. Deduplicate or you double your corpus
   with worse-quality vectors.

4. Two different numbering schemes. Хууль are numbered "14.7 дугаар зүйл".
   Засгийн газрын тогтоол — including Замын хөдөлгөөний дүрэм, the actual
   traffic rules — are numbered "14.7." with no зүйл marker at all, so the
   article splitter returns zero chunks on them. `split_document` dispatches.
"""

import json
import re
import unicodedata

# /Энэ хэсгийг 2020 оны 01 дүгээр сарын 10-ны өдрийн хуулиар нэмсэн./
# The tail after "хуулиар" is usually one verb, but deferred-commencement
# notes run on: "... хуулиар өөрчлөлт оруулсан бөгөөд 2026 оны 11 дүгээр
# сарын 01-ний өдрөөс эхлэн дагаж мөрдөнө./" — keep the tail budget generous
# or those stay in the embedded text.
AMENDMENT_RE = re.compile(r"/\s*Энэ\s+[^/]{0,600}?хуулиар\s+[^/]{0,200}?\s*\.?\s*/")

# Articles inserted by amendment carry a superscript: 12¹ дүгээр зүйл, with
# parts 12¹.1, 12¹.2. fetch_legalinfo folds the <sup> into the digit run, so a
# number here is digits optionally followed by one superscript digit.
NUM = r"\d+[⁰¹²³⁴⁵⁶⁷⁸⁹]?"

# "14.7 дугаар зүйл." / "9 дүгээр зүйл." / "12¹дүгээр зүйл." (no space after a
# superscript in the source markup). The ordinal follows vowel harmony
# (14.7 дугаар, 14.11 дүгээр), so it is captured and echoed into heading_path.
# The lookahead rejects a cross-reference that happens to start a line:
# "16.4 дүгээр зүйлд заасан журмаар ..." is a reference to 16.4, not article
# 16.4, and without it Зөрчил шалган шийдвэрлэх тухай хууль grew a phantom
# chapter 16. The same goes for a reference list that wraps onto a new line:
# "11.2 дугаар зүйл, 15.2 дугаар зүйлийн 1 дэх хэсэг ..." (a comma, not the
# heading's period) — the 2026-12-22 fetch of Зөрчил шалган шийдвэрлэх тухай
# хууль 1.8 had one, and twelve of its parts became a phantom article 11.2.
ARTICLE_RE = re.compile(
    rf"(?m)^\s*({NUM}(?:\.{NUM})?)\s*(дугаар|дүгээр)\s+з[үу]йл(?![а-яөүё])(?!\s*[,;])\s*\.?\s*(.*)$"
)
PART_RE = re.compile(rf"(?m)^\s*({NUM}(?:\.{NUM})*)\.\s*(?=\S)")

AMENDMENT_DATE_RE = re.compile(r"(\d{4})\s*оны\s*(\d{1,2})\s*д[үу]г[эе]{1,2}р\s*сар")

# "1.2." and "1.2.1." — дүрэм clause numbering. Match every depth here and
# filter to top level in code; a negative lookahead breaks on clauses whose
# text opens with a decimal ("12.3. 2.5 тонн").
CLAUSE_RE = re.compile(rf"(?m)^\s*({NUM}(?:\.{NUM})+)\.\s*(?=\S)")

# "Арван дөрөв. Түр ба удаан зогсох" — section titles are spelled-out ordinals.
# The дүрэм has 27 of them, so match the SHAPE; enumerating the ordinal words
# catches only the first 13 and silently drops the rest.
SECTION_HEAD_RE = re.compile(
    r"(?m)^\s*([А-ЯӨҮЁ][а-яөүё]+(?:\s+[а-яөүё]+)?)\.\s*(\S.*)$")


def norm(text: str) -> str:
    text = unicodedata.normalize("NFC", text)
    text = text.replace("\u00a0", " ")
    return re.sub(r"[ \t]+", " ", text)


REPEALED_WHOLE_RE = re.compile(r"^/\s*Энэ\s+(?:зүйлийг|бүлгийг)\s[^/]*хүчингүй\s+болсонд\s+тооцсон")


def strip_amendments(text: str):
    """Return (clean_text, [amendment_notes]).

    A note that a whole article or chapter was repealed is not one of the
    text's own: fetch_legalinfo drops the repealed text, struck through on the
    page, and its note is left behind at the end of the article before it."""
    notes = [m.group(0) for m in AMENDMENT_RE.finditer(text)]
    return AMENDMENT_RE.sub(" ", text), [n for n in notes if not REPEALED_WHOLE_RE.match(n)]


def tidy(text: str) -> str:
    """Collapse runs of spaces and blank lines but KEEP single newlines.

    Parts ("1.", "2.", ...) are recognised at line start. An earlier version
    collapsed every whitespace run to one space, which glued a part onto the
    end of the previous line whenever an amendment note had sat between them —
    article 14.7 then showed 53 of its 62 parts and was sub-chunked at the
    wrong places."""
    text = re.sub(r"[ \t]+", " ", text)
    text = re.sub(r" *\n *", "\n", text)
    text = re.sub(r"\n{2,}", "\n", text)
    return text.strip()


def latest_amendment_year(notes):
    years = [int(m.group(1)) for n in notes for m in AMENDMENT_DATE_RE.finditer(n)]
    return max(years) if years else None


def drop_uppercase_duplicate(text: str) -> str:
    """legalinfo pages sometimes carry an ALL-CAPS mirror of the body.
    Drop lines that are >80% uppercase and long enough to be body text."""
    keep = []
    for line in text.split("\n"):
        letters = [c for c in line if c.isalpha()]
        if len(letters) > 40:
            upper_ratio = sum(c.isupper() for c in letters) / len(letters)
            if upper_ratio > 0.8:
                continue
        keep.append(line)
    return "\n".join(keep)


def split_articles(body: str, law_id: str):
    """Yield one record per зүйл, with parts kept intact inside it."""
    body = drop_uppercase_duplicate(norm(body))
    matches = list(ARTICLE_RE.finditer(body))
    for i, m in enumerate(matches):
        article_no, ordinal = m.group(1), m.group(2)
        heading = m.group(3).strip()
        start = m.end()
        end = matches[i + 1].start() if i + 1 < len(matches) else len(body)
        raw = body[start:end].strip()
        clean, notes = strip_amendments(raw)
        clean = tidy(clean)
        if len(clean) < 30:
            continue
        yield {
            "chunk_id": f"{law_id}:{article_no}",
            "law": law_id,
            "article": article_no,
            "heading": heading,
            "heading_path": f"{article_no} {ordinal} зүйл. {heading}".strip(),
            "text": clean,
            "amendment_notes": notes,
            "last_amended_year": latest_amendment_year(notes),
            "source_url": None,  # fill from the page you fetched
        }


def _section_headings(body: str, tops):
    """Map section number -> its spelled-out title.

    Found by looking back from each section's first clause rather than by
    enumerating ordinal words, which stops working at Арван гурав."""
    out = {}
    for m in tops:
        sec = m.group(1).split(".")[0]
        if sec in out:
            continue
        window = body[max(0, m.start() - 300):m.start()]
        heads = list(SECTION_HEAD_RE.finditer(window))
        # Titles wrap across lines in the source HTML.
        out[sec] = re.sub(r"\s+", " ", heads[-1].group(0).strip()) if heads else ""
    return out


def split_clauses(body: str, law_id: str):
    """Yield one record per top-level clause for documents numbered `1.2.`
    instead of `N дугаар зүйл` — Засгийн газрын тогтоол, of which Замын
    хөдөлгөөний дүрэм is the one that matters here.

    Sub-clauses (`1.2.1.`) stay inside their parent: they are definition list
    items and are meaningless retrieved on their own."""
    body = drop_uppercase_duplicate(norm(body))
    tops = [m for m in CLAUSE_RE.finditer(body) if m.group(1).count(".") == 1]
    headings = _section_headings(body, tops)
    for i, m in enumerate(tops):
        clause_no = m.group(1)
        start = m.end()
        end = tops[i + 1].start() if i + 1 < len(tops) else len(body)
        raw = body[start:end].strip()
        clean, notes = strip_amendments(raw)
        clean = tidy(clean)
        if len(clean) < 30:
            continue
        heading = headings.get(clause_no.split(".")[0], "")
        heading_path = f"{heading} > {clause_no}".strip(" >")
        yield {
            "chunk_id": f"{law_id}:{clause_no}",
            "law": law_id,
            "article": clause_no,
            "heading": heading,
            "heading_path": heading_path,
            # Keep the clause number in the embedded text: users cite дүрэм by
            # number ("дүрмийн 10.4"), so it has to be searchable lexically.
            "text": f"{clause_no}. {clean}",
            "amendment_notes": notes,
            "last_amended_year": latest_amendment_year(notes),
            "source_url": None,
        }


def split_document(body: str, law_id: str):
    """Pick the chunker that fits the document.

    Хууль carry an explicit `зүйл` marker; тогтоол do not. Dispatch on which
    one actually matches so a new document type fails loudly (zero chunks from
    both) rather than silently producing an empty corpus from one."""
    recs = list(split_articles(body, law_id))
    if recs:
        return recs
    return list(split_clauses(body, law_id))


def split_long_article(rec, max_chars=1800, one_part_each=False):
    """Articles like 14.7 have 50+ хэсэг. Sub-chunk on part numbers, but repeat
    the article heading in every sub-chunk so the article number stays in the
    embedded text.

    one_part_each: one sub-chunk per хэсэг (a part longer than max_chars is
    still split, at its items). For Зөрчлийн тухай хууль: each part of its
    articles ("… хууль зөрчих") is an offence of its own with its own fine,
    and parts grouped up to max_chars put unrelated offences in one vector.
    Measured on its chapter 14 (README item 40), dense search found the
    expected article in the first five for 41 of 55 questions instead of 38,
    drunk driving ("хэдэн жилээр хасдаг") at 2 instead of 10."""
    text = rec["text"]
    if len(text) <= max_chars:
        return [rec]
    groups = None
    if one_part_each:
        tops = [m.start() for m in PART_RE.finditer(text) if "." not in m.group(1)]
        if len(tops) >= 2:
            # Text before the first part, if any, stays with it.
            starts = [0] + tops[1:]
            groups = []
            for a, b in zip(starts, starts[1:] + [len(text)]):
                groups.extend([text[a:b]] if b - a <= max_chars else _grouped(text[a:b], max_chars))
    out, seen = [], {}
    for g in groups if groups is not None else _grouped(text, max_chars):
        # legalinfo prints an amended part twice — the text in force now and
        # the text that takes effect on a future date — so the same part
        # number can open two sub-chunks. Keep `part` as printed; make the id
        # unique with an ordinal suffix.
        pm = PART_RE.search(g)
        part = pm.group(1) if pm else "0"
        n = seen[part] = seen.get(part, 0) + 1
        cid = f"{rec['chunk_id']}:p{part}" + (f"-{n}" if n > 1 else "")
        out.append({**rec, "chunk_id": cid, "part": part,
                    "text": f"{rec['heading_path']}\n{g.strip()}"})
    return out


def _grouped(text, max_chars):
    """The text from its first numbered line on, cut at numbered lines into
    pieces of up to max_chars (a piece holding one part is longer if the
    part is)."""
    bounds = [m.start() for m in PART_RE.finditer(text)] + [len(text)]
    out, buf = [], ""
    for a, b in zip(bounds, bounds[1:]):
        piece = text[a:b]
        if buf and len(buf) + len(piece) > max_chars:
            out.append(buf)
            buf = ""
        buf += piece
    if buf.strip():
        out.append(buf)
    return out


if __name__ == "__main__":
    demo = """
14.11 дүгээр зүйл.Усан замын тээврийн тухай хууль зөрчих

1.Тээвэрлэгч хуульд заасан үүргээ биелүүлээгүй нь эрүүгийн хариуцлага
хүлээлгэхээргүй бол хүнийг арван таван нэгжтэй тэнцэх хэмжээний төгрөгөөр
торгоно. /Энэ хэсгийг 2020 оны 01 дүгээр сарын 10-ны өдрийн хуулиар нэмсэн./

14.12 дугаар зүйл.Төрийн тусгай хамгаалалт тогтоосон

1.Тогтоосон дэглэм зөрчсөн бол хүнийг нэг зуун нэгжтэй тэнцэх хэмжээний
төгрөгөөр торгоно.
"""
    law_recs = list(split_articles(demo, "zorchil"))
    assert [r["article"] for r in law_recs] == ["14.11", "14.12"]

    # Amendment-inserted article 12¹ is its own article, not article 1 and not
    # 12.1; its parts keep the superscript too.
    sup_demo = ("12 дугаар зүйл.Мопедын жолооч\n12.1.Мопедын жолооч дүрэм баримтална, "
                "хамгаалалтын малгай өмсөнө.\n"
                "12¹дүгээр зүйл.Скүүтер\n12¹.1.Скүүтерийн жолооч замын хөдөлгөөний "
                "дүрмийг баримтална, хамгаалалтын малгай өмсөнө.\n"
                "13 дугаар зүйл.Явган зорчигч\n13.1.Явган зорчигч явган хүний замаар "
                "явна, байхгүй бол замын хажуугаар явна.\n")
    sup_recs = list(split_articles(sup_demo, "zamiin_ab"))
    assert [r["article"] for r in sup_recs] == ["12", "12¹", "13"], \
        [r["article"] for r in sup_recs]
    assert sup_recs[1]["heading_path"].startswith("12¹ дүгээр зүйл.")
    assert PART_RE.match("12¹.1.Скүүтерийн").group(1) == "12¹.1"

    # A cross-reference at line start is not an article heading.
    assert ARTICLE_RE.search("16.4 дүгээр зүйлд заасан журмаар шийдвэрлэнэ.") is None
    assert ARTICLE_RE.search("16.4 дүгээр зүйл.Гомдол гаргах") is not None
    assert ARTICLE_RE.search("11.2 дугаар зүйл, 15.2 дугаар зүйлийн 1 дэх хэсэгт заасан зөрчил;") is None
    # Vowel harmony: the source says "14.11 дүгээр", not "дугаар".
    assert law_recs[0]["heading_path"].startswith("14.11 дүгээр зүйл.")
    assert law_recs[0]["amendment_notes"] and "хуулиар" not in law_recs[0]["text"]
    for rec in law_recs:
        for c in split_long_article(rec):
            print(json.dumps(c, ensure_ascii=False)[:400])

    # Deferred-commencement note: longer tail after "хуулиар", must still be
    # pulled out of the embedded text.
    deferred = ("2.Торгох шийтгэлийн хэмжээ нь хүнд арваас хорин мянган нэгж байна. "
                "/Энэ хэсэгт 2026 оны 07 дугаар сарын 03-ны өдрийн хуулиар өөрчлөлт "
                "оруулсан бөгөөд 2026 оны 11 дүгээр сарын 01-ний өдрөөс эхлэн дагаж "
                "мөрдөнө./ 3.Нэг нэгж нь нэг мянган төгрөгтэй тэнцүү байна.")
    clean, notes = strip_amendments(deferred)
    assert len(notes) == 1 and "дагаж мөрдөнө" not in clean, clean
    assert latest_amendment_year(notes) == 2026

    # A whole article repealed: fetch_legalinfo drops its struck text, and the
    # note left at the end of the article before is not that article's.
    repealed = ("25 дугаар зүйл.Жолоочийн үүрэг\n25.1.Жолооч замын хөдөлгөөний дүрмийг баримтална.\n"
                "/Энэ хэсгийг 2020 оны 01 дүгээр сарын 10-ны өдрийн хуулиар өөрчлөн найруулсан./\n"
                "/Энэ зүйлийг 2015 оны 12 дугаар сарын 04-ний өдрийн хуулиар хүчингүй болсонд тооцсон/\n"
                "55 дугаар зүйл.Хууль хүчин төгөлдөр болох\n"
                "55.1.Энэ хуулийг 2016 оны 01 дүгээр сарын 01-ний өдрөөс эхлэн дагаж мөрдөнө.\n")
    rep_recs = list(split_articles(repealed, "zamiin_ab"))
    assert [r["article"] for r in rep_recs] == ["25", "55"], [r["article"] for r in rep_recs]
    assert len(rep_recs[0]["amendment_notes"]) == 1 and rep_recs[0]["last_amended_year"] == 2020
    assert "хүчингүй" not in rep_recs[0]["text"]
    # One part per chunk: the items of a part stay in it, and a long article's
    # parts are not grouped.
    long_rec = {"chunk_id": "zorchil:14.7", "law": "zorchil", "article": "14.7",
                "heading_path": "14.7 дугаар зүйл. Х",
                "text": ("1.Эрхгүй жолоодсон бол торгоно.\n"
                         "5.Жолооч:\n5.1.согтуурсан үедээ жолоодсон;\n5.3.зайлсхийсэн бол торгоно.\n"
                         "6.Ядарсан үедээ жолоодсон бол торгоно.\n")}
    each = split_long_article(long_rec, max_chars=80, one_part_each=True)
    assert [c["chunk_id"] for c in each] == ["zorchil:14.7:p1", "zorchil:14.7:p5", "zorchil:14.7:p6"], \
        [c["chunk_id"] for c in each]
    assert each[1]["text"] == "14.7 дугаар зүйл. Х\n5.Жолооч:\n5.1.согтуурсан үедээ жолоодсон;\n5.3.зайлсхийсэн бол торгоно."
    # A part longer than the limit is still cut, at its items.
    parts = [c["part"] for c in split_long_article(long_rec, max_chars=50, one_part_each=True)]
    assert parts == ["1", "5", "5.3", "6"], parts
    # Grouped up to the limit, as before: part 5's first line went with part 1.
    parts = [c["part"] for c in split_long_article(long_rec, max_chars=60)]
    assert parts == ["1", "5.1", "5.3", "6"], parts
    # A part repealed is the article's own amendment.
    _, part_notes = strip_amendments("3.Жолооч. /Энэ хэсгийг 2023 оны 01 дүгээр сарын 06-ны "
                                     "өдрийн хуулиар хүчингүй болсонд тооцсон./")
    assert latest_amendment_year(part_notes) == 2023

    # Замын хөдөлгөөний дүрэм format: no зүйл marker, decimal clauses, and a
    # section title written as a spelled-out ordinal.
    durem_demo = """
Арван хоёр. Тээврийн хэрэгслийн хурд

12.1. Жолооч нь тээврийн хэрэгслийн хурдыг замын байдал, харагдах орчныг
харгалзан сонгоно.

12.2. Суудлын автомашин хорооллын доторх замд 20 км/цагийн хурдтай явна:
12.2.1. сургуулийн орчимд хурдаа сааруулна;
12.2.2. явган хүний гарцад бүрэн зогсоно.
"""
    recs = split_document(durem_demo, "durem")
    assert [r["article"] for r in recs] == ["12.1", "12.2"], [r["article"] for r in recs]
    # 12.2.1 / 12.2.2 must stay INSIDE 12.2, not become chunks of their own.
    assert "12.2.1." in recs[1]["text"]
    assert recs[1]["heading"] == "Арван хоёр. Тээврийн хэрэгслийн хурд"
    for rec in recs:
        for c in split_long_article(rec):
            print(json.dumps(c, ensure_ascii=False)[:400])
    print("clause-splitter tests passed")
