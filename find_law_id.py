"""
Find a legalinfo.mn lawId by title, without scraping the whole site.

    python find_law_id.py                      # re-resolve every title in WANTED
    python find_law_id.py "АВТОТЭЭВРИЙН ТУХАЙ"

Why this is not a search call: legalinfo.mn has no public search API. Its
listing endpoint (`/mn/ajaxListBody/`) accepts a `title` filter but the server
ignores it for unauthenticated callers — it always returns the unfiltered first
page. What it does honour is `page` and `sort=title`, and the list is ordered by
the Mongolian Cyrillic alphabet across 682 pages.

So: binary search. ~10 requests per title instead of 682, which keeps this
polite toward a government service. The alphabet below is the collation the
server sorts by; note Ө sorts after О and Ү after У, which plain codepoint
comparison gets wrong (Ө is U+04E8, far past Я).
"""

import argparse
import json
import pathlib
import re
import time

import requests

BASE = "https://legalinfo.mn"
LIST_URL = f"{BASE}/mn/ajaxListBody/"
CACHE = pathlib.Path(__file__).parent / ".cache" / "lawlist"
LAST_PAGE = 682

HEADERS = {
    "User-Agent": "mn-traffic-assistant/0.1 (public-service RAG; contact: you@example.mn)",
    "X-Requested-With": "XMLHttpRequest",
    "Accept-Language": "mn,en;q=0.8",
}

ALPHABET = "АБВГДЕЁЖЗИЙКЛМНОӨПРСТУҮФХЦЧШЩЪЫЬЭЮЯ"
ORDER = {ch: i for i, ch in enumerate(ALPHABET)}

# Titles this tool was used to resolve, keyed as in fetch_legalinfo.LAWS. All
# six are now in LAWS; the table stays as the default work list so a re-run
# after a legalinfo re-publish shows whether any id moved.
WANTED = {
    "eruugiin": "ЭРҮҮГИЙН ХУУЛЬ",
    "irgenii": "ИРГЭНИЙ ХУУЛЬ",
    "daatgal": "ЖОЛООЧИЙН ДААТГАЛЫН ТУХАЙ",
    "avto_teever": "АВТОТЭЭВРИЙН ТУХАЙ",
    "avliga": "АВЛИГЫН ЭСРЭГ ХУУЛЬ",
    "irgenii_heregt": "ИРГЭНИЙ ХЭРЭГ ШҮҮХЭД ХЯНАН ШИЙДВЭРЛЭХ ТУХАЙ",
}

ENTRY_RE = re.compile(r'lawId=(\d+)"[^>]*class="act-name[^>]*>([^<]{0,200})')


def sort_key(title: str):
    """Collation key matching the server's ordering. Anything outside the
    Mongolian alphabet (digits, quotes, latin) sorts before every letter, which
    is what page 1 shows."""
    out = []
    for ch in title.upper():
        if ch in ORDER:
            out.append(ORDER[ch] + 2)
        elif ch.isspace():
            out.append(0)
        else:
            out.append(1)
    return out


def fetch_page(page: int, ttl_days: int = 7):
    CACHE.mkdir(parents=True, exist_ok=True)
    path = CACHE / f"p{page}.json"
    if path.exists() and (time.time() - path.stat().st_mtime) < ttl_days * 86400:
        return json.loads(path.read_text(encoding="utf-8"))
    r = requests.post(LIST_URL, headers=HEADERS,
                      data={"page": page, "sort": "title"}, timeout=60)
    r.raise_for_status()
    html = r.json().get("Html", "")
    entries = [(i, re.sub(r"\s+", " ", t).strip())
               for i, t in ENTRY_RE.findall(html)]
    path.write_text(json.dumps(entries, ensure_ascii=False), encoding="utf-8")
    time.sleep(1.5)  # be polite
    return entries


def find_page(target: str):
    """Smallest page whose first title is >= target."""
    key = sort_key(target)
    lo, hi = 1, LAST_PAGE
    while lo < hi:
        mid = (lo + hi) // 2
        entries = fetch_page(mid)
        if not entries:
            hi = mid - 1
            continue
        if sort_key(entries[0][1]) < key:
            lo = mid + 1
        else:
            hi = mid
    return lo


def search(target: str, window: int = 2):
    # window=2 (±2 pages, ~100 entries) rather than 1: the server's collation
    # and this one disagree on punctuation — it sorts "X, Y" before "X Y" and
    # this sorts them the other way. That never reorders across pages, which is
    # all the binary search relies on, but it can shift a hit a page or two.
    page = find_page(target)
    seen, hits = set(), []
    for p in range(max(1, page - window), min(LAST_PAGE, page + window) + 1):
        for law_id, title in fetch_page(p):
            if law_id in seen:
                continue
            seen.add(law_id)
            up = title.upper()
            if up.startswith(target.upper()) or target.upper() in up:
                hits.append((law_id, title))
    # Exact titles first: an amendment act contains the base title as a prefix.
    hits.sort(key=lambda h: (h[1].upper() != target.upper(), len(h[1])))
    return page, hits


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("titles", nargs="*", help="titles to look up")
    ap.add_argument("--window", type=int, default=2,
                    help="pages to scan either side of the located page")
    args = ap.parse_args()

    targets = args.titles or list(WANTED.values())
    rev = {v: k for k, v in WANTED.items()}

    for target in targets:
        key = rev.get(target, "")
        print(f"\n=== {target}" + (f"   (key: {key})" if key else ""))
        page, hits = search(target, args.window)
        print(f"  located around page {page}, {len(hits)} candidate(s)")
        for law_id, title in hits[:8]:
            mark = "  <-- exact" if title.upper() == target.upper() else ""
            print(f"    lawId={law_id:<16} {title[:78]}{mark}")
        if not hits:
            print("    nothing matched — check the exact spelling on the site")

    print("\nConfirm with:  python verify_law_ids.py <lawId>")


if __name__ == "__main__":
    main()
