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


def strip_amendments(text: str):
    """Return (clean_text, [amendment_notes])."""
    notes = [m.group(0) for m in AMENDMENT_RE.finditer(text)]
    return AMENDMENT_RE.sub(" ", text), notes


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


def split_long_article(rec, max_chars=1800):
    """Articles like 14.7 have 50+ хэсэг. Sub-chunk on part numbers, but repeat
    the article heading in every sub-chunk so the article number stays in the
    embedded text."""
    if len(rec["text"]) <= max_chars:
        return [rec]
    bounds = [m.start() for m in PART_RE.finditer(rec["text"])] + [len(rec["text"])]
    out, buf, buf_start = [], "", None
    seen = {}

    def emit(part, text):
        # legalinfo prints an amended part twice — the text in force now and
        # the text that takes effect on a future date — so the same part
        # number can open two sub-chunks. Keep `part` as printed; make the id
        # unique with an ordinal suffix.
        n = seen[part] = seen.get(part, 0) + 1
        cid = f"{rec['chunk_id']}:p{part}" + (f"-{n}" if n > 1 else "")
        out.append({**rec, "chunk_id": cid, "part": part,
                    "text": f"{rec['heading_path']}\n{text.strip()}"})

    for a, b in zip(bounds, bounds[1:]):
        piece = rec["text"][a:b]
        if buf and len(buf) + len(piece) > max_chars:
            emit(buf_start, buf)
            buf, buf_start = "", None
        if buf_start is None:
            pm = PART_RE.match(rec["text"], a)
            buf_start = pm.group(1) if pm else str(a)
        buf += piece
    if buf.strip():
        emit(buf_start, buf)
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
