#!/usr/bin/env python3
"""Build the Skye-specialist fine-tuning dataset from the shared message evals.

The model being tuned is the Dell's reader (role `extraction`, today
qwen3:4b-instruct-2507 on the P4). The training samples are rendered EXACTLY
as `server/app/messages/understand.py` renders a call — same PROMPT (read live
out of that file so there is one source of truth), same timetable block, same
"THE MESSAGE" line — and the target is the strict `UnderstandOut` JSON.

Held-out discipline (the repo's one rule about evals): any line whose split is
`heldout` or `ctx-heldout` is NEVER written to the training set. The judge
after tuning stays `server/evals/messages` on the same held-out lines, so the
before/after comparison is honest.

Usage:
    python3 research/mvp-model/make_dataset.py            # writes train.jsonl + dev.jsonl here
    python3 research/mvp-model/make_dataset.py --labels phone_labels.jsonl
        # also folds in an export of the phone's LabelBook verdicts
        # (one JSON per line: {"text","chat","group","sender","now","kind",
        #  "unit","date","time","venue"} — only 'right' verdicts)

No third-party imports; runs anywhere Python 3.10+ runs.
"""

from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
EVALS = ROOT / "shared" / "evals" / "messages"
UNDERSTAND = ROOT / "server" / "app" / "messages" / "understand.py"

TRAIN_SPLITS = {"dev", "acts", "ctx-dev"}
HELDOUT_SPLITS = {"heldout", "ctx-heldout"}
SOURCES = ["golden.jsonl", "v2.jsonl", "pack.jsonl", "acts.jsonl", "context.jsonl"]
DAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]


def serving_prompt() -> str:
    """The live PROMPT string from understand.py, so tuning and serving never drift."""
    src = UNDERSTAND.read_text(encoding="utf-8")
    m = re.search(r'^PROMPT = """(.*?)"""', src, re.S | re.M)
    if not m:
        raise SystemExit("PROMPT not found in server/app/messages/understand.py")
    return m.group(1).replace('\\\n', "")


def timetable() -> tuple[str, list[str]]:
    data = json.loads((EVALS / "timetable.json").read_text(encoding="utf-8"))
    slots = data["slots"]
    table = "\n".join(
        f"- {DAYS[s['weekday']]} {s['start']}-{s['end']} {s['code']}"
        + (f" in {s['venue']}" if s.get("venue") else "")
        for s in slots
    )
    units = sorted({s["code"] for s in slots})
    return table, units


def render(prompt: str, table: str, units: list[str], row: dict) -> str:
    """Mirror understand._render for an eval row (no learned block, no history
    beyond the row's `before` line)."""
    history = ""
    if row.get("before"):
        b = row["before"]
        if isinstance(b, dict):
            history = f"[{str(b.get('at',''))[:16]}] {b.get('sender') or '?'}: {b.get('text','')[:300]}"
        else:
            history = f"[?] ?: {str(b)[:300]}"
    kind = "group" if row.get("group", True) else "direct chat"
    return (
        f"{prompt}\n\nNOW: {row['now']}\nHis units: {', '.join(units)}\n"
        f"His weekly timetable:\n{table}\n\n"
        f"Conversation: {row.get('chat', 'chat')} ({kind})\n"
        f"Earlier lines:\n{history or '(none)'}\n\n"
        f"THE MESSAGE [{str(row['now'])[:16]}] {row.get('sender') or '?'}: {row['text']}"
    )


def summary_of(row: dict, kind: str) -> str:
    """A short deterministic summary (the field is free text; keep it boring)."""
    text = " ".join(str(row.get("text", "")).split())
    words = text.split()[:10]
    s = " ".join(words)
    return s[:140] if s else kind


def target_json(row: dict) -> str | None:
    e = row.get("expect") or {}
    kinds = e.get("kind")
    if isinstance(kinds, list):
        if not kinds:
            return None
        kind = kinds[0]
    else:
        kind = kinds
    if not kind:
        return None
    out = {
        "kind": kind,
        "unit": e.get("unit"),
        "summary": e.get("summary") or summary_of(row, kind),
        "title": e.get("title"),
        "date": e.get("date"),
        "time": e.get("time"),
        "venue": e.get("venue"),
        "needs_reply": bool(e.get("needs_reply", False)),
        "confidence": 0.9 if kind not in ("fyi", "noise") else 0.8,
    }
    return json.dumps(out, ensure_ascii=False)


def label_row(d: dict) -> dict:
    """Normalize a phone LabelBook export line into an eval-shaped row."""
    return {
        "id": d.get("id", "label"),
        "split": "labels",
        "chat": d.get("chat", "chat"),
        "group": d.get("group", True),
        "sender": d.get("sender"),
        "text": d["text"],
        "before": d.get("before"),
        "now": d.get("now") or "2026-11-15T12:00:00+03:00",
        "expect": {k: d.get(k) for k in ("kind", "unit", "date", "time", "venue")},
    }


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--labels", type=Path, default=None,
                    help="optional phone LabelBook export (right verdicts only)")
    ap.add_argument("--out", type=Path, default=Path(__file__).parent)
    args = ap.parse_args()

    prompt = serving_prompt()
    table, units = timetable()

    train: list[dict] = []
    dev: list[dict] = []
    skipped_heldout = 0

    rows: list[dict] = []
    for name in SOURCES:
        p = EVALS / name
        if not p.exists():
            continue
        for line in p.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if line:
                rows.append(json.loads(line))
    if args.labels:
        for line in args.labels.read_text(encoding="utf-8").splitlines():
            if line.strip():
                rows.append(label_row(json.loads(line)))

    heldout_texts = {r["text"].strip().lower() for r in rows if r.get("split") in HELDOUT_SPLITS}
    for row in rows:
        split = row.get("split", "")
        if split == "labels" and row["text"].strip().lower() in heldout_texts:
            skipped_heldout += 1
            continue
        if split in HELDOUT_SPLITS:
            skipped_heldout += 1
            continue
        if split not in TRAIN_SPLITS and split != "labels":
            continue
        tgt = target_json(row)
        if tgt is None:
            continue
        sample = {
            "id": row.get("id"),
            "messages": [
                {"role": "user", "content": render(prompt, table, units, row)},
                {"role": "assistant", "content": tgt},
            ],
        }
        # one in eight lines kept aside as a quick training sanity check
        (dev if (len(train) + len(dev)) % 8 == 7 else train).append(sample)

    args.out.mkdir(parents=True, exist_ok=True)
    for name, data in (("train.jsonl", train), ("dev.jsonl", dev)):
        with open(args.out / name, "w", encoding="utf-8") as f:
            for s in data:
                f.write(json.dumps(s, ensure_ascii=False) + "\n")
    print(f"train: {len(train)}  dev: {len(dev)}  heldout kept OUT: {skipped_heldout}")
    print(f"wrote {args.out / 'train.jsonl'} and dev.jsonl")
    print("Judge after tuning stays server/evals/messages on the held-out lines.")


if __name__ == "__main__":
    main()
