"""
Benchmark embedding models for Mongolian legal retrieval.

This is the Phase 0 gate. If no configuration gets recall@10 above ~0.85 on a
real (not synthetic) question set, the product is not viable yet and no amount
of application code will fix it.

Install:
    pip install sentence-transformers rank-bm25 numpy

Run:
    python eval_retrieval.py --corpus corpus.jsonl --questions questions_answerable.jsonl
    python eval_retrieval.py ... --models BAAI/bge-m3      # one model only

corpus.jsonl format (one chunk per line), produced by fetch_legalinfo.py:
    {"chunk_id": "zorchil:14.7:p5", "law": "zorchil", "article": "14.7",
     "part": "5", "heading_path": "14.7 дугаар зүйл. Замын хөдөлгөөний ...",
     "text": "..."}

Both arms index heading_path + text, the same payload embed_load.py stores and
HybridRetriever.java searches, so these numbers describe the production
configuration and not a more favourable one.
"""

import argparse
import json
import re
from collections import defaultdict

import numpy as np

# --- candidates to compare. Add/remove freely; there is no published Mongolian
# --- benchmark, so YOUR numbers on YOUR corpus are the only signal that counts.
MODELS = [
    "BAAI/bge-m3",
    "intfloat/multilingual-e5-large",
    "Qwen/Qwen3-Embedding-0.6B",
    "sentence-transformers/paraphrase-multilingual-mpnet-base-v2",
]

# e5 models require asymmetric prefixes; Qwen3-Embedding wants an instruction on
# the query side only. Others take raw text.
PREFIX = {
    "intfloat/multilingual-e5-large": ("query: ", "passage: "),
    "Qwen/Qwen3-Embedding-0.6B": (
        "Instruct: Given a legal question, retrieve the law article that answers it\n"
        "Query: ", ""),
}

# Qwen3-Embedding ships with max_seq_length 32768. Legal articles are already
# sub-chunked to ~1800 chars, so a 512 window loses nothing. Even capped, that
# model runs at ~4 min per batch of 16 on a 12-core CPU (eval4.log) against
# ~25 s for bge-m3 — a nine-hour run. Benchmark it on a GPU or skip it with
# --models; it is not a self-hosting candidate on CPU anyway.
DEFAULT_MAX_SEQ = 512


def doc_text(c):
    """What gets indexed. Must match the embed payload in embed_load.py."""
    return f"{c.get('heading_path', '')}\n{c['text']}"


def char_ngrams(text, n_min=3, n_max=5):
    """Character n-grams as BM25 tokens.

    Word-level BM25 fails on Mongolian: 'хууль', 'хуулийн', 'хуулиар' are the
    same lemma with different suffixes and share no token. Character n-grams
    recover the shared stem without needing a morphological analyser.
    """
    t = re.sub(r"[^\w\s]", " ", text.lower())
    t = re.sub(r"\s+", " ", t).strip()
    grams = []
    for word in t.split():
        for n in range(n_min, n_max + 1):
            if len(word) < n:
                break
            grams += [word[i:i + n] for i in range(len(word) - n + 1)]
    return grams


def load_jsonl(path):
    with open(path, encoding="utf-8") as f:
        return [json.loads(line) for line in f if line.strip()]


def is_hit(chunk, question):
    """A retrieved chunk counts as relevant if it is from an expected law and,
    when the question names an article, from that article."""
    laws = (question.get("expected_law") or "").split(",")
    laws = [x.strip() for x in laws if x.strip()]
    if laws and chunk.get("law") not in laws:
        return False
    art = question.get("expected_article")
    if art and chunk.get("article") != art:
        return False
    return bool(laws)


def metrics(ranked_chunks, question, ks=(1, 5, 10, 20)):
    rels = [is_hit(c, question) for c in ranked_chunks]
    out = {f"recall@{k}": float(any(rels[:k])) for k in ks}
    rr = 0.0
    for i, r in enumerate(rels, 1):
        if r:
            rr = 1.0 / i
            break
    out["mrr"] = rr
    return out


def run_bm25(corpus, questions, top_k):
    from rank_bm25 import BM25Okapi
    bm25 = BM25Okapi([char_ngrams(doc_text(c)) for c in corpus])
    results = {}
    for q in questions:
        scores = bm25.get_scores(char_ngrams(q["q"]))
        order = np.argsort(scores)[::-1][:top_k]
        results[q["id"]] = [corpus[i] for i in order]
    return results


def run_dense(model_name, corpus, questions, top_k, max_seq=DEFAULT_MAX_SEQ):
    from sentence_transformers import SentenceTransformer
    model = SentenceTransformer(model_name)
    if model.max_seq_length and model.max_seq_length > max_seq:
        print(f"  (capping max_seq_length {model.max_seq_length} -> {max_seq})")
        model.max_seq_length = max_seq
    qp, pp = PREFIX.get(model_name, ("", ""))
    # prepend the heading path: it carries the article number and chapter, which
    # is often the only thing distinguishing two otherwise similar provisions
    docs = [f"{pp}{doc_text(c)}" for c in corpus]
    D = model.encode(docs, normalize_embeddings=True,
                     batch_size=16, show_progress_bar=True)
    Q = model.encode([f"{qp}{q['q']}" for q in questions],
                     normalize_embeddings=True, batch_size=16)
    sims = Q @ D.T
    results = {}
    for i, q in enumerate(questions):
        order = np.argsort(sims[i])[::-1][:top_k]
        results[q["id"]] = [corpus[j] for j in order]
    return results


def fuse_rrf(run_a, run_b, k=60, top_k=20):
    """Reciprocal rank fusion of a sparse and a dense run."""
    fused = {}
    for qid in run_a:
        scores = defaultdict(float)
        pool = {}
        for run in (run_a, run_b):
            for rank, c in enumerate(run.get(qid, []), 1):
                scores[c["chunk_id"]] += 1.0 / (k + rank)
                pool[c["chunk_id"]] = c
        ranked = sorted(scores, key=scores.get, reverse=True)[:top_k]
        fused[qid] = [pool[cid] for cid in ranked]
    return fused


def report(name, run, questions):
    scored = [metrics(run[q["id"]], q) for q in questions if q.get("expected_law")]
    if not scored:
        print(f"{name}: no gold-labelled questions")
        return
    agg = {k: np.mean([s[k] for s in scored]) for k in scored[0]}
    line = "  ".join(f"{k}={v:.3f}" for k, v in agg.items())
    print(f"{name:52s} n={len(scored):3d}  {line}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus", required=True)
    ap.add_argument("--questions", required=True)
    ap.add_argument("--top-k", type=int, default=20)
    ap.add_argument("--models", nargs="*", default=MODELS,
                    help="subset of dense models to run (default: all)")
    ap.add_argument("--max-seq-length", type=int, default=DEFAULT_MAX_SEQ)
    args = ap.parse_args()

    corpus = load_jsonl(args.corpus)
    questions = [q for q in load_jsonl(args.questions) if q.get("expected_law")]
    print(f"{len(corpus)} chunks, {len(questions)} labelled questions\n")

    sparse = run_bm25(corpus, questions, args.top_k)
    report("bm25-char3-5", sparse, questions)

    for m in args.models:
        try:
            dense = run_dense(m, corpus, questions, args.top_k, args.max_seq_length)
        except Exception as e:
            print(f"{m:52s} SKIPPED ({type(e).__name__}: {e})")
            continue
        report(f"dense::{m}", dense, questions)
        report(f"hybrid::{m}+bm25", fuse_rrf(sparse, dense, top_k=args.top_k),
               questions)


if __name__ == "__main__":
    main()
