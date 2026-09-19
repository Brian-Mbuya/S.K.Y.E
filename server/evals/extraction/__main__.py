"""JarvisExtractEval — question extraction against hand-labelled papers.

    uv run python -m evals.extraction validate                    # is gold.json scoreable?
    uv run python -m evals.extraction suggest "COSC 473 Exam.pdf" --extract  # draft to label
    uv run python -m evals.extraction run                         # score what is stored
    uv run python -m evals.extraction run --extract               # re-extract first (needs brain)
    uv run python -m evals.extraction run --freeze                # record the floor (reviewed)

Needs the database (and, with --extract, the configured models). Writes
results.json and results.md beside this file.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
from datetime import UTC, datetime
from pathlib import Path

from app.brain.model_config import build_brain
from app.config import get_settings
from app.db import SessionLocal
from evals.extraction.benchmark import (
    GOLD_PATH,
    MANIFEST_PATH,
    Suite,
    current_fingerprint,
    is_frozen,
    load,
)
from evals.extraction.runner import render_markdown, run, suggest

RESULTS_JSON = Path(__file__).parent / "results.json"
RESULTS_MD = Path(__file__).parent / "results.md"


def _validate() -> int:
    suite = load()
    problems = suite.check()
    for problem in problems:
        print(f"  ! {problem}")
    print(f"{len(suite.approved)} approved paper(s), {len(suite.pending)} draft(s)")
    return 1 if problems else 0


async def _suggest(filename: str, paper_id: str | None, extract: bool) -> int:
    settings = get_settings()
    async with SessionLocal() as session:
        brain = await build_brain(session, settings) if extract else None
        draft = await suggest(
            session, settings.jarvis_user_id, filename, paper_id=paper_id, brain=brain
        )
    if draft is None:
        print(f"no document named {filename!r}")
        return 1
    suite = load()
    if any(p.id == draft.id for p in suite.papers):
        print(f"{draft.id!r} is already in gold.json; delete it first to re-draft")
        return 1
    suite.papers.append(draft)
    _write_suite(suite)
    print(f"drafted {draft.id!r}: {len(draft.questions)} row(s). Correct it in gold.json,")
    print("then set approved: true and run with --freeze.")
    return 0


def _write_suite(suite: Suite) -> None:
    GOLD_PATH.write_text(suite.model_dump_json(indent=2) + "\n", encoding="utf-8")


async def _run(extract: bool, freeze: bool, read_print: bool) -> int:
    frozen, _ = is_frozen()
    if not frozen and not freeze:
        print("! gold.json does not match MANIFEST.json.")
        print("  The gold set is frozen on purpose. Re-freeze only deliberately, with")
        print("  --freeze, and review the diff.")
        return 2

    suite = load()
    problems = suite.check()
    if problems:
        for problem in problems:
            print(f"  ! {problem}")
        return 1

    settings = get_settings()
    async with SessionLocal() as session:
        brain = await build_brain(session, settings) if extract else None
        log = await run(
            session,
            suite,
            user_id=settings.jarvis_user_id,
            brain=brain,
            extract=extract,
            read_print=read_print,
        )

    metrics = log.report.metrics()
    print(f"\nJarvisExtractEval  ({len(log.report.scores)} paper(s) scored)\n")
    for name, value in metrics.items():
        rendered = "n/a" if value is None else f"{value * 100:5.1f}%"
        print(f"  {name:26} {rendered}")
    for paper_id, reason in log.skipped.items():
        print(f"  skipped {paper_id}: {reason}")
    for note in log.notes:
        print(f"  note: {note}")

    RESULTS_JSON.write_text(
        json.dumps(
            {
                "ran_at": datetime.now(UTC).isoformat(),
                "extracted": extract,
                "path": "model only" if extract and not read_print else "print, model fallback",
                "metrics": metrics,
                "papers": log.report.by_paper(),
                "skipped": log.skipped,
                "notes": log.notes,
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    RESULTS_MD.write_text(render_markdown(log, suite), encoding="utf-8")

    if freeze:
        previous = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
        MANIFEST_PATH.write_text(
            json.dumps(
                {
                    "frozen_at": previous.get("frozen_at") or datetime.now(UTC).date().isoformat(),
                    "gold_sha256": current_fingerprint(),
                    "paper_count": len(suite.approved),
                    "built_against": suite.built_against,
                    # The first real numbers, never overwritten: the before that
                    # makes every later after mean something.
                    "baseline": previous.get("baseline") or dict(metrics),
                    # What the gate enforces. Ratchets with each improvement.
                    "floor": dict(metrics),
                    "floor_updated": datetime.now(UTC).date().isoformat(),
                    "note": previous.get("note", ""),
                },
                indent=2,
            )
            + "\n",
            encoding="utf-8",
        )
        print(f"\nfrozen: {GOLD_PATH.name} @ {current_fingerprint()[:16]}…")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("validate", help="check gold.json is scoreable")
    draft = commands.add_parser("suggest", help="draft a paper from the system's rows")
    draft.add_argument("filename", help="the document's filename as ingested")
    draft.add_argument("--id", default=None, help="paper id (default: from the filename)")
    draft.add_argument("--extract", action="store_true", help="run extraction first")
    scoring = commands.add_parser("run", help="score approved papers")
    scoring.add_argument("--extract", action="store_true", help="re-run extraction first")
    scoring.add_argument(
        "--model-only",
        action="store_true",
        help="with --extract: skip the print, measure the model",
    )
    scoring.add_argument("--freeze", action="store_true", help="record the floor")
    args = parser.parse_args()

    if args.command == "validate":
        return _validate()
    if args.command == "suggest":
        return asyncio.run(_suggest(args.filename, args.id, args.extract))
    return asyncio.run(_run(args.extract, args.freeze, not args.model_only))


if __name__ == "__main__":
    sys.exit(main())
