"""
Fetch law texts from legalinfo.mn and emit corpus.jsonl for the benchmark.

    pip install requests beautifulsoup4 lxml
    python fetch_legalinfo.py --out corpus.jsonl

Raw HTML is cached under .cache/ so re-running costs nothing. Be polite: this
is a government service and you will be hitting it from Mongolia.

IMPORTANT — verify any law ID you add before trusting the output.
legalinfo.mn hosts both consolidated law texts AND standalone amendment acts
("ЗӨРЧЛИЙН ТУХАЙ ХУУЛЬД НЭМЭЛТ, ӨӨРЧЛӨЛТ ОРУУЛАХ ТУХАЙ"). An amendment act
reads like the real law but only contains the changed articles. Ingesting one
by mistake gives you a corpus that looks fine and is missing 90% of the law.
The fetcher warns when a page title contains "НЭМЭЛТ, ӨӨРЧЛӨЛТ ОРУУЛАХ", but
it cannot tell that a complete, valid law is simply the WRONG law — use
find_law_id.py to locate an id and verify_law_ids.py to read its title.
"""

import argparse
import hashlib
import json
import pathlib
import re
import sys
import time

import requests
from bs4 import BeautifulSoup

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from ingest_legalinfo import split_document, split_long_article  # noqa: E402

BASE = "https://legalinfo.mn"
CACHE = pathlib.Path(__file__).parent / ".cache"

# law_key -> (url, human name).
#
# Every id below has been checked with verify_law_ids.py: the page title matches
# the statute named here and the body is the consolidated text, not an
# amendment act. The first draft of this table had eruugiin/daatgal/irgenii
# pointing at unrelated statutes, so re-run the verifier after ANY change here.
LAWS = {
    "zorchil":        ("/mn/detail?lawId=12695",  "Зөрчлийн тухай"),
    "zorchil_shalgan":("/mn/detail?lawId=12696",  "Зөрчил шалган шийдвэрлэх тухай"),
    "zamiin_ab":      ("/mn/detail/11224",        "Замын хөдөлгөөний аюулгүй байдлын тухай"),
    "durem":          ("/mn/detail?lawId=208663", "Замын хөдөлгөөний дүрэм"),
    "eruugiin":       ("/mn/detail?lawId=11634",  "Эрүүгийн хууль"),
    "daatgal":        ("/mn/detail?lawId=256",    "Жолоочийн даатгалын тухай"),
    "irgenii":        ("/mn/detail?lawId=299",    "Иргэний хууль"),
    "avto_teever":    ("/mn/detail?lawId=29",     "Автотээврийн тухай"),
    "avliga":         ("/mn/detail?lawId=8928",   "Авлигын эсрэг хууль"),
    "irgenii_heregt": ("/mn/detail?lawId=302",    "Иргэний хэрэг шүүхэд хянан шийдвэрлэх тухай"),
}

INLINE_TAGS = ["span", "a", "b", "strong", "i", "em", "u", "font", "small", "mark"]

# Laws whose long articles are cut one хэсэг per chunk (split_long_article):
# in Зөрчлийн тухай хууль each part is an offence of its own.
ONE_PART_PER_CHUNK = {"zorchil"}

# legalinfo keeps repealed text on the consolidated page, struck through, next
# to the note that repealed it ("/Энэ зүйлийг 2015 оны 12 дугаар сарын 04-ний
# өдрийн хуулиар хүчингүй болсонд тооцсон/"), and strikes a word an amendment
# took out of a sentence that stays. Until 2026-12-25 <s> and <strike> were
# unwrapped as formatting, so all of it was loaded as law in force: articles
# 26–54 of Замын хөдөлгөөний аюулгүй байдлын тухай хууль, the fines in
# minimum monthly wages that Зөрчлийн тухай хууль replaced, came first for
# drunk driving, above Зөрчлийн тухай хууль 14.7.
STRUCK_TAGS = ["s", "strike", "del"]
LINE_THROUGH = re.compile(r"text-decoration\s*:[^;\"]*line-through", re.IGNORECASE)

AMENDMENT_TITLE = re.compile(r"НЭМЭЛТ,?\s*ӨӨРЧЛӨЛТ\s+ОРУУЛАХ", re.IGNORECASE)

# Page chrome that survives tag stripping because it is plain link text inside
# the body container: the "Хэвлэх" (Print) link sits directly above every
# article, so without this it becomes the first token of half the corpus. The
# rest is the toolbar rendered after the signature line.
UI_NOISE_LINES = {"Хэвлэх", "Хуулбарлах", "Татах", "Pdf", "Word", "Хуваалцах",
                  "Сонсох / Сонгосон утга сонсох", "Текст томруулах",
                  "Текст багасгах", "A"}

# The Mongolian text of a хууль ends with the Speaker's signature. Everything
# after it on a legalinfo page is the English translation (when one exists)
# and the page toolbar — thousands of lines that would otherwise be swallowed
# into the last article. Иргэний хууль carries ~14k lines of English this way.
SIGNATURE_RE = re.compile(r"^\s*МОНГОЛ\s+УЛСЫН\s+ИХ\s+ХУРЛЫН\s+(?:ДЭД\s+)?ДАРГА\b")

SUPERSCRIPT = str.maketrans("0123456789", "⁰¹²³⁴⁵⁶⁷⁸⁹")


def latin_heavy(line: str) -> bool:
    """True for lines that are mostly Latin letters: English translation
    fragments on pages that have no signature line to cut at."""
    letters = [c for c in line if c.isalpha()]
    if len(letters) < 15:
        return False
    return sum("a" <= c.lower() <= "z" for c in letters) / len(letters) > 0.6

HEADERS = {
    "User-Agent": "mn-traffic-assistant/0.1 (public-service RAG; contact: you@example.mn)",
    "Accept-Language": "mn,en;q=0.8",
}


def fetch(url: str, ttl_days: int = 7) -> str:
    CACHE.mkdir(exist_ok=True)
    key = hashlib.sha1(url.encode()).hexdigest()[:16]
    path = CACHE / f"{key}.html"
    if path.exists() and (time.time() - path.stat().st_mtime) < ttl_days * 86400:
        return path.read_text(encoding="utf-8")
    r = requests.get(url, headers=HEADERS, timeout=60)
    r.raise_for_status()
    r.encoding = r.apparent_encoding or "utf-8"
    path.write_text(r.text, encoding="utf-8")
    time.sleep(2.0)  # be polite
    return r.text


def extract_body(html: str):
    """Return (title, body_text). Strips nav, footer, script, the registration
    form, and the giant profession/industry <select> lists that legalinfo
    renders on every page."""
    soup = BeautifulSoup(html, "lxml")

    for tag in soup(["script", "style", "nav", "footer", "header",
                     "select", "option", "form", "button"]):
        tag.decompose()

    title = ""
    if soup.title and soup.title.string:
        title = soup.title.string.strip()

    # Articles added by amendment are numbered with a superscript:
    # "12<sup>1</sup> дүгээр зүйл" is article 12¹, a different article from
    # 12 and from 12.1. get_text() would emit the <sup> as its own line and the
    # article regex would then read "1 дүгээр зүйл" — article 1, again — which
    # is how the first corpus ended up with 435 duplicate chunk ids. Fold the
    # superscript into the number and merge the adjacent text nodes.
    for sup in soup.find_all("sup"):
        sup.replace_with(sup.get_text(strip=True).translate(SUPERSCRIPT))
    # Struck through is repealed: gone, before the formatting is unwrapped.
    for tag in soup.find_all(STRUCK_TAGS) + soup.find_all(style=LINE_THROUGH):
        if not tag.decomposed:
            tag.decompose()
    # Inline formatting must not break a line either: get_text("\n") puts a
    # newline between every text node, so an amendment highlighted in a
    # <span> split "эцэг, эх" into "эцэг\n, эх".
    for tag in soup.find_all(INLINE_TAGS):
        tag.unwrap()
    soup.smooth()

    # The law body is the largest text block on the page. Rather than guess at
    # a CSS class that may change, take the densest container.
    best, best_len = None, 0
    for div in soup.find_all(["div", "article", "section"]):
        txt = div.get_text("\n", strip=True)
        if len(txt) > best_len:
            best, best_len = div, len(txt)
    body = (best or soup).get_text("\n", strip=True)

    lines = body.split("\n")
    for i, line in enumerate(lines):
        if SIGNATURE_RE.match(line):
            lines = lines[:i]
            break
    lines = [l for l in lines
             if l.strip() not in UI_NOISE_LINES and not latin_heavy(l)]
    body = re.sub(r"\n{3,}", "\n\n", "\n".join(lines))
    return title, body


def self_test():
    """Struck-through text is dropped, its note and the text in force stay."""
    html = ("<html><body><div><p>1 дүгээр зүйл.Зорилт</p><p>1.1.Энэ хуулийн зорилт.</p>"
            "<p><s>2 дугаар зүйл.Хуучин зүйл</s></p>"
            "<p><s>2.1.Нэг сарын хөдөлмөрийн хөлсний доод хэмжээгээр торгоно.</s></p>"
            "<p>/Энэ зүйлийг 2015 оны 12 дугаар сарын 04-ний өдрийн хуулиар хүчингүй болсонд тооцсон/</p>"
            "<p>3.1.Суурин газрын гадна <strike>цагт 70 км,</strike> цагт 80 км хурдтай явна.</p>"
            "<p><span style='font-family:Arial; text-decoration: line-through'>хуучин</span>"
            "<span>шинэ үг</span></p></div></body></html>")
    _, body = extract_body(html)
    for gone in ("Хуучин зүйл", "хөдөлмөрийн", "70 км", "хуучин"):
        assert gone not in body, (gone, body)
    for kept in ("1.1.Энэ хуулийн зорилт.", "цагт 80 км", "шинэ үг", "хүчингүй болсонд тооцсон"):
        assert kept in body, (kept, body)
    print("fetch self-test passed")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="corpus.jsonl")
    ap.add_argument("--only", nargs="*", help="subset of law keys")
    ap.add_argument("--self-test", action="store_true", help="check extract_body and exit")
    args = ap.parse_args()
    if args.self_test:
        self_test()
        return

    keys = args.only or list(LAWS)
    total = 0
    with open(args.out, "w", encoding="utf-8") as f:
        for key in keys:
            if key not in LAWS:
                print(f"  ! unknown law key: {key}")
                continue
            path, name = LAWS[key]
            url = BASE + path
            print(f"\n[{key}] {name}\n  {url}")
            try:
                html = fetch(url)
            except Exception as e:
                print(f"  ! fetch failed: {e}")
                continue

            title, body = extract_body(html)
            print(f"  title: {title[:90]}")
            if AMENDMENT_TITLE.search(title):
                print("  !! WARNING: this looks like an AMENDMENT ACT, not the "
                      "consolidated law. Fix the lawId before using this.")
            if len(body) < 2000:
                print(f"  !! WARNING: body only {len(body)} chars — extraction "
                      "probably failed. Inspect .cache/ HTML by hand.")

            # split_document, not split_articles: Замын хөдөлгөөний дүрэм is a
            # Government resolution numbered "12.1." with no зүйл marker, and
            # the article splitter alone yields zero chunks from it.
            n = 0
            for rec in split_document(body, key):
                rec["law_name"] = name
                rec["source_url"] = url
                for c in split_long_article(rec, one_part_each=key in ONE_PART_PER_CHUNK):
                    f.write(json.dumps(c, ensure_ascii=False) + "\n")
                    n += 1
            print(f"  -> {n} chunks")
            if n == 0:
                print("  !! WARNING: 0 chunks — neither зүйл nor decimal-clause "
                      "numbering matched. Inspect .cache/ HTML by hand.")
            total += n

    print(f"\nwrote {total} chunks to {args.out}")
    if total < 500:
        print("Fewer than 500 chunks across all laws almost certainly means an "
              "extraction problem, not a small corpus. Check the warnings above.")


if __name__ == "__main__":
    main()
