"""
A stand-in for TEI's POST /embed, for a machine whose Docker VM cannot hold
TEI (bge-m3 on TEI's CPU image peaks above 3.6 GB while it loads).

It runs the ONNX weights TEI itself downloads (the hfcache volume) with graph
optimisation and the memory arena off, one text at a time: about 1.5 GB.
CLS pooling (1_Pooling/config.json) and L2 normalisation, as TEI does with
normalize=true. Checked against TEI's own vectors: cosine 0.9999999+ on
unchanged chunks (2026-12-22), so vectors from both can sit in one table.

    serve   python tei_standin.py serve <bge-m3 snapshot dir> [port]
    check   python tei_standin.py check corpus.jsonl
            embeds a sample of chunks whose text is unchanged in the DB and
            compares with the stored vectors; exits 1 below cosine 0.999.
            Needs EMBEDDING_BASE_URL (the stand-in) and PG_DSN.

README, "Refreshing the corpus", has the docker command that runs both and
then embed_load.py --embed-changed against it.
"""
import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


def serve(snapshot, port):
    import numpy as np
    import onnxruntime as ort
    from tokenizers import Tokenizer  # tokenizers<1: 1.0 dropped encode_batch

    tok = Tokenizer.from_file(f"{snapshot}/tokenizer.json")
    tok.enable_truncation(max_length=8192)          # TEI's --auto-truncate
    tok.enable_padding(pad_id=tok.token_to_id("<pad>"), pad_token="<pad>")
    so = ort.SessionOptions()
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_DISABLE_ALL
    so.enable_cpu_mem_arena = False
    sess = ort.InferenceSession(f"{snapshot}/onnx/model.onnx", so,
                                providers=["CPUExecutionProvider"])
    names = [i.name for i in sess.get_inputs()]

    def one(text):
        # One text per run: without graph optimisation, attention over a
        # padded batch of long chunks does not fit beside other containers.
        e = tok.encode(text)
        ids = np.array([e.ids], dtype=np.int64)
        feed = {"input_ids": ids, "attention_mask": np.array([e.attention_mask], dtype=np.int64)}
        if "token_type_ids" in names:
            feed["token_type_ids"] = np.zeros_like(ids)
        h = sess.run(None, feed)[0]                   # token embeddings
        v = h[0, 0, :] if h.ndim == 3 else h[0]       # CLS
        return (v / np.linalg.norm(v)).astype(np.float32).tolist()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200 if self.path == "/health" else 404)
            self.end_headers()

        def do_POST(self):
            if self.path != "/embed":
                self.send_response(404)
                self.end_headers()
                return
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            inputs = body["inputs"] if isinstance(body["inputs"], list) else [body["inputs"]]
            out = json.dumps([one(t) for t in inputs]).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(out)

        def log_message(self, *args):
            pass

    print(f"tei_standin on 127.0.0.1:{port}", flush=True)
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()


def check(corpus):
    import numpy as np
    import psycopg
    import requests

    rows = {json.loads(l)["chunk_id"]: json.loads(l) for l in open(corpus, encoding="utf-8") if l.strip()}
    with psycopg.connect(os.environ["PG_DSN"]) as c:
        db = {cid: (hp, txt, np.array(json.loads(v))) for cid, hp, txt, v in c.execute(
            "SELECT chunk_id, heading_path, text, embedding::text FROM chunk WHERE embedding IS NOT NULL")}
    same = [k for k, r in rows.items()
            if k in db and (r.get("heading_path") or "", r["text"]) == (db[k][0] or "", db[k][1])]
    pick = same[::max(1, len(same) // 12)][:12]
    if not pick:
        sys.exit("no unchanged chunk to compare against")
    # The same text embed_load.py embeds.
    payload = [f"{rows[k].get('heading_path', '')}\n{rows[k]['text']}" for k in pick]
    got = requests.post(os.environ["EMBEDDING_BASE_URL"] + "/embed",
                        json={"inputs": payload, "normalize": True}, timeout=600).json()
    cos = [float(np.dot(g, db[k][2]) / np.linalg.norm(db[k][2])) for k, g in zip(pick, got)]
    print(f"cosine vs stored vectors: {min(cos):.7f} .. {max(cos):.7f} over {len(cos)} chunks")
    sys.exit(0 if min(cos) > 0.999 else 1)


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "serve":
        serve(sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 8090)
    elif len(sys.argv) == 3 and sys.argv[1] == "check":
        check(sys.argv[2])
    else:
        sys.exit(__doc__)
