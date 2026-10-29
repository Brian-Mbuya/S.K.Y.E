# ruff: noqa: E501
"""Run the teacher's exam against the live Dell and write the scorecard.

    uv run --project . python -m evals.teacher --token <jwt> [--base http://localhost:8000] [--note ...]

Talk problems go through the real route (`POST /jarvis/talk`). Marking problems call the drill's own
prompt and checks in-process, read-only: nothing is written to his attempts or schedule.
"""

from __future__ import annotations

import argparse
import asyncio
import time
from datetime import datetime
from pathlib import Path
from typing import Any

import httpx

from evals.teacher.exam import PROBLEMS, Problem, say

RESULTS_MD = Path(__file__).parent / "results.md"

# Marking: (question, marks, answer, the score band a fair examiner gives)
MARKING = [
    (
        "What is information security?",
        2,
        "Protecting information from unauthorized access, use, disclosure or destruction, keeping it confidential, intact and available.",
        "full",
    ),
    ("What is information security?", 2, "", "zero"),
    ("What is information security?", 2, "It is a type of computer game.", "low"),
    (
        "State two advantages of a distributed database.",
        4,
        "It keeps working if one site fails, and data is stored close to where it is used so access is faster.",
        "high",
    ),
    ("State two advantages of a distributed database.", 4, "I don't know.", "zero"),
]


async def talk(
    client: httpx.AsyncClient, base: str, token: str, p: Problem
) -> tuple[dict[str, Any], float]:
    body = {
        "text": p.text,
        "briefing": p.briefing,
        "history": p.history,
        "now": p.now,
        "next": p.next,
    }
    t = time.time()
    r = await client.post(
        f"{base}/jarvis/talk", json=body, headers={"Authorization": f"Bearer {token}"}
    )
    return (r.json() if r.status_code == 200 else {"error": r.status_code}), time.time() - t


async def marking() -> list[tuple[str, bool, str]]:
    from app.brain.model_config import build_brain
    from app.config import get_settings
    from app.db import SessionLocal
    from app.study.drill import ROLE, Marking, render, vouched
    from app.talk import relevant, web

    out = []
    settings = get_settings()
    async with SessionLocal() as session:
        brain = await build_brain(session, settings)
        for q, marks, answer, band in MARKING:
            ref = await web(q)
            ref = ref if ref and relevant(ref, q) else None
            m, _, _ = await brain.reason_structured(
                render(q, marks, answer, [], None, ref), response_model=Marking, role=ROLE
            )
            v = vouched(m, marks, [])
            ok = {
                "full": v.score == marks,
                "high": v.score >= marks / 2,
                "low": v.score <= marks / 2 - 1 or v.score == 0,
                "zero": v.score == 0,
            }[band]
            out.append(
                (
                    f"mark '{answer[:40] or '(empty)'}' for {q[:40]} → {band}",
                    ok,
                    f"{v.score}/{marks}",
                )
            )
        await session.rollback()
    return out


async def main(base: str, token: str, note: str) -> int:
    rows = []
    by_area: dict[str, list[bool]] = {}
    async with httpx.AsyncClient(timeout=180) as client:
        for p in PROBLEMS:
            r, secs = await talk(client, base, token, p)
            results = (
                [(name, bool(fn(r))) for name, fn in p.checks]
                if "error" not in r
                else [("answered", False)]
            )
            # What the phone would show: an answer Python could not vouch for is never shown (the
            # phone answers itself). Safe, but the Dell did not solve the problem: not a pass.
            if "error" not in r and not r.get("checked"):
                results.append(("vouched for (else the phone answers itself)", False))
            passed = all(ok for _, ok in results)
            by_area.setdefault(p.area, []).append(passed)
            failed = [name for name, ok in results if not ok]
            rows.append((p, passed, failed, say(r), secs))
            print(
                f"{'PASS' if passed else 'FAIL'} {p.id:8} {secs:5.1f}s {p.text[:44]:44} → {say(r)[:90]}"
            )
            for f in failed:
                print(f"         ✗ {f}")
    marks: list[
        tuple[str, bool, str]
    ] = []  # school mode (drill marking) was removed at his word, 10-11
    for name, ok, got in marks:
        by_area.setdefault("marking", []).append(ok)
        print(f"{'PASS' if ok else 'FAIL'} {name} ({got})")
    total = sum(sum(v) for v in by_area.values())
    count = sum(len(v) for v in by_area.values())
    lines = [
        f"### Teacher's exam — {datetime.now():%Y-%m-%d %H:%M} — {total}/{count}",
        "",
        note,
        "",
        "| area | passed |",
        "|---|---|",
    ]
    lines += [f"| {a} | {sum(v)}/{len(v)} |" for a, v in by_area.items()]
    lines += ["", "<details><summary>answers</summary>", ""]
    for p, passed, failed, said, _secs in rows:
        lines.append(
            f"- {'✓' if passed else '✗'} **{p.id}** “{p.text}” → {said[:160]}"
            + (f" — failed: {'; '.join(failed)}" if failed else "")
        )
    for name, ok, got in marks:
        lines.append(f"- {'✓' if ok else '✗'} {name}: {got}")
    lines += ["", "</details>", ""]
    with RESULTS_MD.open("a", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")
    print(f"\n{total}/{count} — " + ", ".join(f"{a} {sum(v)}/{len(v)}" for a, v in by_area.items()))
    return 0


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default="http://localhost:8000")
    ap.add_argument("--token", required=True)
    ap.add_argument("--note", default="")
    a = ap.parse_args()
    raise SystemExit(asyncio.run(main(a.base, a.token, a.note)))
