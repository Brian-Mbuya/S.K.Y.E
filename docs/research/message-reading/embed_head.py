"""EmbeddingGemma + a small head on the v2 message set (step 6 of the plan, 2026-10-27).

Run on the Dell, from server/, after `ollama pull embeddinggemma`:

    uv run python ../docs/research/message-reading/embed_head.py
    uv run python ../docs/research/message-reading/embed_head.py --model embeddinggemma --dims 256

Needs only numpy and httpx (both already in the server's venv) and Ollama on localhost:11434.
Trains a softmax head on the dev lines + synthetic-train.txt, scores the 148 held-out lines, and
prints the same numbers as head_proto.py (char n-grams: 126/148, 4 junk tasks, 1 missed change).
`--fake` swaps the embedder for hashed character n-grams, to check the script without Ollama.
Read only: no database, no writes, nothing loaded but the embedding model.
"""

from __future__ import annotations

import argparse
import hashlib
import sys
from pathlib import Path

import httpx
import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[2] / "server"))
from evals.messages.v2 import cases, near  # noqa: E402

CLASS_KINDS = {"move", "cancel", "venue"}


def synthetic() -> list[tuple[str, bool, str]]:
    out = []
    for raw in (HERE / "synthetic-train.txt").read_text(encoding="utf-8").splitlines():
        if raw.startswith("#") or not raw.strip():
            continue
        kind, group, text = raw.split("|", 2)
        out.append((text, group == "1", kind))
    return out


def ollama(texts: list[str], model: str, dims: int) -> np.ndarray:
    vecs = []
    with httpx.Client(timeout=120) as c:
        for i in range(0, len(texts), 32):
            # EmbeddingGemma was trained with task prompts; classification uses this one.
            batch = [f"task: classification | query: {t}" for t in texts[i : i + 32]]
            r = c.post("http://localhost:11434/api/embed", json={"model": model, "input": batch})
            r.raise_for_status()
            vecs += r.json()["embeddings"]
    v = np.array(vecs, dtype=np.float64)[:, :dims]  # Matryoshka: the first dims are a smaller model
    return v / np.linalg.norm(v, axis=1, keepdims=True)


def fake(texts: list[str], dims: int) -> np.ndarray:
    v = np.zeros((len(texts), dims))
    for i, t in enumerate(texts):
        s = f" {t.lower()} "
        for n in (3, 4):
            for j in range(len(s) - n + 1):
                h = int(hashlib.md5(s[j : j + n].encode()).hexdigest()[:8], 16)
                v[i, h % dims] += 1
    return v / np.maximum(np.linalg.norm(v, axis=1, keepdims=True), 1e-9)


def train(x: np.ndarray, y: np.ndarray, k: int, epochs: int = 400, lr: float = 0.5, l2: float = 1e-3):
    w = np.zeros((x.shape[1], k))
    b = np.zeros(k)
    onehot = np.eye(k)[y]
    weight = (len(y) / (k * np.bincount(y, minlength=k).clip(1)))[y][:, None]  # balanced classes
    for _ in range(epochs):
        z = x @ w + b
        p = np.exp(z - z.max(1, keepdims=True))
        p /= p.sum(1, keepdims=True)
        g = (p - onehot) * weight / len(y)
        w -= lr * (x.T @ g + l2 * w)
        b -= lr * g.sum(0)
    return w, b


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default="embeddinggemma")
    ap.add_argument("--dims", type=int, default=768)
    ap.add_argument("--fake", action="store_true")
    a = ap.parse_args()
    all_cases = cases()
    held = [c for c in all_cases if c.split == "heldout"]
    syn = [s for s in synthetic() if not any(near(s[0], h.text) for h in held)]
    tr = [(c.text, c.kinds[0]) for c in all_cases if c.split != "heldout"] + [(t, k) for t, _, k in syn]
    kinds = sorted({k for _, k in tr})
    texts = [t for t, _ in tr] + [c.text for c in held]
    v = fake(texts, a.dims) if a.fake else ollama(texts, a.model, a.dims)
    xtr, xte = v[: len(tr)], v[len(tr) :]
    y = np.array([kinds.index(k) for _, k in tr])
    w, b = train(xtr, y, len(kinds))
    z = xte @ w + b
    p = np.exp(z - z.max(1, keepdims=True))
    p /= p.sum(1, keepdims=True)
    right = junk = missed = 0
    for c, row in zip(held, p, strict=True):
        kind, conf = kinds[int(row.argmax())], float(row.max())
        ok = kind in c.kinds
        right += ok
        junk += (not ok) and kind == "task" and conf >= 0.4
        missed += (not ok) and c.kinds[0] in CLASS_KINDS
    name = "fake hashed n-grams" if a.fake else f"{a.model} ({a.dims} dims)"
    print(f"{name}: held-out kind {right}/{len(held)}, junk tasks {junk}, missed class changes {missed}")
    print("compare: char n-gram head 126/148 (4, 1); Gemma 4 E2B 137/148; P4 4B 122/148")
    return 0


if __name__ == "__main__":
    sys.exit(main())
