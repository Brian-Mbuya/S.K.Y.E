"""The P4 reading his days through the real path: ``render`` → the model → ``vouch`` (2026-10-14).

No database writes, no budget, no backlog: each digest is read as ``reflect_one`` reads it. While a
run goes, the card is sampled (temperature, memory, power) so the cost column is measured, not
quoted; after it, Ollama says how much of the model sat on the card.
"""

from __future__ import annotations

import json
import os
import subprocess
import threading
import time as clock
import urllib.request
from dataclasses import dataclass, field
from datetime import datetime

from app.brain.provider import BrainProvider
from app.learning.reflect import ROLE, Reflection, render, vouch
from evals.reflection.score import Fixture, Run, Score


async def read(brain: BrainProvider, f: Fixture, role: str = ROLE) -> Run:
    start = clock.perf_counter()
    try:
        out, _usage, _cost = await brain.reason_structured(
            render(f.digest), response_model=Reflection, role=role
        )
    except Exception as exc:  # a failed call is no reading, as in the backlog
        print(f"  ! {f.id}: {type(exc).__name__}: {str(exc)[:200]}")
        return Run(f.id, clock.perf_counter() - start, None, f"{type(exc).__name__}")
    return Run(f.id, clock.perf_counter() - start, out)


@dataclass
class Card:
    """The P4 sampled every two seconds while a run goes: the hottest, fullest and hungriest."""

    peak_c: float | None = None
    peak_mib: float | None = None
    peak_w: float | None = None
    samples: int = 0
    _stop: threading.Event = field(default_factory=threading.Event)
    _thread: threading.Thread | None = None

    def _poll(self) -> None:
        while not self._stop.wait(2.0):
            try:
                line = subprocess.run(
                    [
                        "nvidia-smi",
                        "--query-gpu=temperature.gpu,memory.used,power.draw",
                        "--format=csv,noheader,nounits",
                    ],
                    capture_output=True,
                    text=True,
                    timeout=5,
                ).stdout.strip()
                c, mib, w = (float(x) for x in line.split(",")[:3])
            except (OSError, ValueError, subprocess.SubprocessError):
                continue
            self.samples += 1
            self.peak_c = max(self.peak_c or c, c)
            self.peak_mib = max(self.peak_mib or mib, mib)
            self.peak_w = max(self.peak_w or w, w)

    def __enter__(self) -> Card:
        self._thread = threading.Thread(target=self._poll, daemon=True)
        self._thread.start()
        return self

    def __exit__(self, *_: object) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join(timeout=10)


def loaded(model: str) -> tuple[float, float] | None:
    """(GB in all, GB on the card) for ``model`` as Ollama holds it now, or None."""
    base = os.environ.get("OLLAMA_BASE_URL", "http://127.0.0.1:11434").rstrip("/")
    name = model.split("/", 1)[-1]
    try:
        with urllib.request.urlopen(base + "/api/ps", timeout=5) as r:
            models = json.load(r).get("models", [])
    except (OSError, ValueError):
        return None
    for m in models:
        if m.get("name") == name or m.get("model") == name:
            return round(m.get("size", 0) / 1e9, 2), round(m.get("size_vram", 0) / 1e9, 2)
    return None


COLS = [
    "runs",
    "failed",
    "sentences_kept",
    "empty_summary",
    "block_as_stay",
    "guesses_kept",
    "wrong_day",
    "plain_answer",
    "restraint",
    "consistent",
    "p50_s",
    "p95_s",
]


def render_markdown(
    model: str,
    when: datetime,
    scores: dict[str, Score],
    card: Card,
    size: tuple[float, float] | None,
    samples: list[tuple[Fixture, Run]],
    note: str = "",
) -> str:
    lines = [
        f"### {model} — {when:%Y-%m-%d %H:%M}",
        "",
        "| days | " + " | ".join(COLS) + " |",
        "|---|" + "---|" * len(COLS),
    ]
    for name in ("fixtures", "real", "all"):
        if scores[name].runs:
            row = scores[name].row()
            lines.append(f"| {name} | " + " | ".join(row[c] for c in COLS) + " |")
    held = f"{size[1]} of {size[0]} GB on the card" if size else "not reported"
    lines += [
        "",
        f"Cost: model {held}; card peak {card.peak_c} °C, {card.peak_mib} MiB, "
        f"{card.peak_w} W ({card.samples} samples).",
    ]
    if note:
        lines += ["", note]
    if samples:
        lines += ["", "<details><summary>what Python kept (fixtures)</summary>", ""]
        for f, run in samples:
            if run.raw is None:
                lines.append(f"- {f.id}: failed ({run.error})")
                continue
            summary, guesses = vouch(run.raw, f.digest)
            said = "; ".join(f"{g['key']} = {g['value']}" for g in guesses) or "no guess"
            lines.append(f"- {f.id} ({f.note}): {summary or '(nothing kept)'} — {said}")
        lines += ["", "</details>"]
    return "\n".join(lines)
