"""The Dell's message reader on the shared golden set (2026-10-09, dual brain M1).

    uv run python -m evals.messages validate                       # is the golden set well formed?
    uv run python -m evals.messages run                            # the configured extraction role
    uv run python -m evals.messages run --model <litellm string>   # another model, same params

``--model`` overrides the role's model string for this run only, keeping its params (api_base,
instructor mode, think): the ``models`` rows are never edited. Opt-in, never on the push gate.
Appends a section to ``results.md`` beside this file.
"""

from __future__ import annotations

import argparse
import asyncio
import sys
from datetime import datetime
from pathlib import Path

from app.brain.model_config import ModelSpec, load_models, resolve
from app.brain.provider import BrainProvider
from app.config import get_settings
from app.db import SessionLocal
from app.messages.understand import ROLE
from evals.messages.benchmark import check, load, score, timetable
from evals.messages.runner import read, render_markdown

RESULTS_MD = Path(__file__).parent / "results.md"


def _validate() -> int:
    cases = load()
    problems = check(cases)
    for p in problems:
        print(f"  ! {p}")
    held = sum(c.split == "heldout" for c in cases)
    print(f"{len(cases)} cases, {held} held out")
    return 1 if problems else 0


# The pack's own cases (19 Oct, Brian's recommendation pack, brief 07): posts with costs, Sheng,
# an injection attempt. Kept beside the frozen golden set, never in it, and scored as dev.
PACK_PATH = Path(__file__).resolve().parents[3] / "shared" / "evals" / "messages" / "pack.jsonl"


async def _run(
    model: str | None, role: str, limit: int | None, note: str, pack: bool = False
) -> int:
    cases = load() + (load(PACK_PATH) if pack else [])
    if problems := check(cases):
        print("golden set is not scoreable: " + "; ".join(problems))
        return 1
    cases = cases[:limit] if limit else cases
    slots = timetable()
    settings = get_settings()
    async with SessionLocal() as session:
        models = await load_models(session, settings)
    spec = resolve(models, role)
    if model:
        models = {**models, role: ModelSpec(model, dict(spec.params))}
    used = resolve(models, role).model_string
    brain = BrainProvider(models=models, api_key=settings.gemini_api_key)
    readings = {}
    for i, case in enumerate(cases, 1):
        r = await read(brain, case, slots, role)
        readings[case.id] = r
        print(f"{i:3d}/{len(cases)} {r.seconds:5.1f}s {case.id} {str(r.kind):8} {case.text[:50]}")
    scores = score(cases, readings)
    md = render_markdown(f"{used} ({role})", datetime.now(), scores, note)
    print(md)
    header = (
        "# The Dell's message reader on the golden set\n\n"
        "Appended by `python -m evals.messages run`. "
        "Metrics: `shared/evals/messages/README.md`.\n\n"
    )
    prior = RESULTS_MD.read_text(encoding="utf-8") if RESULTS_MD.exists() else header
    RESULTS_MD.write_text(prior.rstrip() + "\n\n" + md, encoding="utf-8")
    return 0


def main(argv: list[str]) -> int:
    # Emoji in the lines; a Windows console is cp1252.
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(prog="evals.messages")
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("validate")
    run = sub.add_parser("run")
    run.add_argument("--model", default=None, help="override the role's model string for this run")
    run.add_argument("--role", default=ROLE)
    run.add_argument("--limit", type=int, default=None)
    run.add_argument("--note", default="")
    run.add_argument("--pack", action="store_true", help="add the pack's own cases (pack.jsonl)")
    args = parser.parse_args(argv)
    if args.cmd == "validate":
        return _validate()
    return asyncio.run(_run(args.model, args.role, args.limit, args.note, args.pack))


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
