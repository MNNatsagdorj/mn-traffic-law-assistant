"""
Check what a legalinfo.mn law ID actually points at, before you trust it.

    python verify_law_ids.py                    # check every id in LAWS
    python verify_law_ids.py 12490 208663       # check candidate ids
    python verify_law_ids.py detail/11224       # path-style ids work too

Why this exists: three of the first seven ids in fetch_legalinfo.LAWS pointed
at completely unrelated statutes, and one of them (`irgenii`) silently
contributed 434 chunks of the Criminal Procedure Law to a corpus labelled Civil
Code. The fetcher only warns about amendment acts; it cannot tell that a valid,
complete law is simply the *wrong* law. A human has to read the title.

legalinfo.mn has no public search API, so use find_law_id.py to locate a
candidate id by title, then paste the number here to confirm before editing
LAWS.
"""

import sys

import fetch_legalinfo as F
from ingest_legalinfo import split_document


def check(ident: str):
    """ident is a bare lawId, or a `detail/NNN` path fragment."""
    path = f"/mn/{ident}" if "/" in ident else f"/mn/detail?lawId={ident}"
    url = F.BASE + path
    try:
        html = F.fetch(url)
    except Exception as e:
        print(f"  ! fetch failed: {e}")
        return
    title, body = F.extract_body(html)
    n = len(split_document(body, "probe"))

    # Top-level records only; the fetcher sub-chunks long ones further, so its
    # final counts are higher. This number is a sanity signal, not a total.
    print(f"  title  : {title[:100]}")
    print(f"  body   : {len(body):,} chars -> {n} top-level records")
    if F.AMENDMENT_TITLE.search(title):
        print("  !! AMENDMENT ACT — contains only the changed articles.")
    if n == 0:
        print("  !! 0 chunks — neither зүйл nor decimal-clause numbering matched.")
    elif len(body) < 2000:
        print("  !! body suspiciously short — extraction probably failed.")


def main():
    args = sys.argv[1:]
    if args:
        for ident in args:
            print(f"\n[{ident}] {F.BASE}/mn/detail?lawId={ident}")
            check(ident)
    else:
        for key, (path, name) in F.LAWS.items():
            ident = path.split("lawId=")[-1] if "lawId=" in path else path.removeprefix("/mn/")
            print(f"\n[{key}] expected: {name}")
            check(ident)
    print("\nCompare each title against the law you expect. A title that names a "
          "different statute means the id is wrong — fix LAWS in "
          "fetch_legalinfo.py before re-running the fetcher.")


if __name__ == "__main__":
    main()
