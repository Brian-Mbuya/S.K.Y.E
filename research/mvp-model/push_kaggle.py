#!/usr/bin/env python3
"""Build and push the Skye-reader fine-tune as a Kaggle GPU kernel.

Needs the Kaggle CLI with a token (~/.kaggle/access_token or KAGGLE_API_TOKEN); never commit it.
Data is inlined into the kernel source, so no Kaggle dataset upload is needed.

    python3 research/mvp-model/push_kaggle.py --user <kaggle-username> [--train DIR]
    kaggle kernels status <user>/skye-reader-tune
    kaggle kernels output <user>/skye-reader-tune -p OUT

--train DIR points at a make_dataset.py output (default: this folder), e.g. one rebuilt
with --labels from his real verdicts. Held-out lines are always rebuilt from the evals.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import make_dataset as m  # noqa: E402


def heldout() -> list[dict]:
    prompt = m.serving_prompt()
    table, units = m.timetable()
    out = []
    for name in m.SOURCES:
        p = m.EVALS / name
        if not p.exists():
            continue
        for line in p.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            r = json.loads(line)
            if r.get("split") not in m.HELDOUT_SPLITS:
                continue
            k = (r.get("expect") or {}).get("kind")
            k = k if isinstance(k, list) else [k]
            if k and k[0]:
                out.append({"id": r["id"], "prompt": m.render(prompt, table, units, r),
                            "kinds": k, "abstain_ok": bool(r.get("abstain_ok"))})
    return out


def jsonl(path: Path) -> list[dict]:
    return [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines() if x.strip()]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--user", required=True)
    ap.add_argument("--train", type=Path, default=HERE)
    ap.add_argument("--slug", default="skye-reader-tune")
    a = ap.parse_args()

    src = (HERE / "kaggle_kernel_template.py").read_text(encoding="utf-8")
    for key, data in (("__TRAIN__", jsonl(a.train / "train.jsonl")),
                      ("__DEV__", jsonl(a.train / "dev.jsonl")),
                      ("__HELD__", heldout())):
        blob = json.dumps(data, ensure_ascii=False)
        if "'''" in blob:
            raise SystemExit("data contains ''' — cannot inline")
        src = src.replace(key, blob)

    with tempfile.TemporaryDirectory() as d:
        (Path(d) / "kernel.py").write_text(src, encoding="utf-8")
        (Path(d) / "kernel-metadata.json").write_text(json.dumps({
            "id": f"{a.user}/{a.slug}", "title": a.slug, "code_file": "kernel.py",
            "language": "python", "kernel_type": "script", "is_private": True,
            "enable_gpu": True, "enable_internet": True, "machine_shape": "NvidiaTeslaT4",
            "dataset_sources": [], "competition_sources": [], "kernel_sources": [],
        }), encoding="utf-8")
        return subprocess.run(["kaggle", "kernels", "push", "-p", d]).returncode


if __name__ == "__main__":
    raise SystemExit(main())
