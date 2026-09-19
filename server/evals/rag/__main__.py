"""CLI for the RAG benchmark.

    uv run python -m evals.rag suggest    # draft candidates from the corpus
    uv run python -m evals.rag validate   # check the file before spending calls
    uv run python -m evals.rag run        # score the approved cases

Run inside the server container, which has the database and the API key.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
from pathlib import Path

from app.brain.model_config import build_brain
from app.config import get_settings
from app.db import SessionLocal
from evals.rag import benchmark as bench
from evals.rag.runner import DEFAULT_K, run_benchmark
from evals.rag.suggest import review_sheet, suggest_answerable, suggest_unanswerable

DEFAULT_PATH = Path(__file__).parent / "benchmark.json"


async def _draft(answerable: int, unanswerable: int) -> list[bench.Case]:
    """Everything that needs the database and the model. File IO stays in
    ``main`` so nothing blocking happens inside the event loop."""
    settings = get_settings()
    async with SessionLocal() as session:
        brain = await build_brain(session, settings)
        print("Reading your corpus and drafting candidates…", flush=True)
        cases = await suggest_answerable(
            session, settings.jarvis_user_id, brain=brain, max_pages=answerable
        )
        cases += await suggest_unanswerable(
            session, settings.jarvis_user_id, brain=brain, count=unanswerable
        )
    return cases


def _suggest(path: Path, answerable: int, unanswerable: int, sheet: Path) -> int:
    cases = asyncio.run(_draft(answerable, unanswerable))

    existing = bench.load(path) if path.exists() else bench.Benchmark()
    existing, added = bench.merge_candidates(existing, cases)
    bench.save(existing, path)
    sheet.write_text(review_sheet([c for c in existing.cases if not c.approved]), encoding="utf-8")

    print(f"Added {added} candidate(s) to {path}")
    print(f"Review sheet: {sheet}")
    print(f"Benchmark now: {existing.summary()}")
    print('\nNothing is scored until you set "approved": true on a case.')
    return 0


def _validate(path: Path) -> int:
    benchmark = bench.load(path)
    problems: list[str] = []
    seen: set[str] = set()
    for case in benchmark.cases:
        if case.id in seen:
            problems.append(f"{case.id}: duplicate id")
        seen.add(case.id)
        if case.approved:
            problems.extend(f"{case.id}: {issue}" for issue in case.check())

    print(benchmark.summary())
    unanswerable = sum(1 for c in benchmark.approved if not c.answerable)
    if benchmark.approved and unanswerable < max(1, len(benchmark.approved) // 8):
        print(
            f"warning: only {unanswerable} approved unanswerable case(s). A set without "
            "them cannot tell a grounded system from a lucky one."
        )
    if problems:
        print("\nProblems:")
        for problem in problems:
            print(f"  - {problem}")
        return 1
    print("No problems.")
    return 0


async def _score(
    benchmark: bench.Benchmark, k: int, *, retrieval_only: bool, index_candidates: bool
):
    settings = get_settings()
    async with SessionLocal() as session:
        brain = await build_brain(session, settings)
        how = "retrieval only" if retrieval_only else "full"
        source = "index candidates" if index_candidates else "every chunk"
        print(f"Scoring {len(benchmark.approved)} case(s) at k={k} ({how}, {source})…", flush=True)
        return await run_benchmark(
            session,
            settings.jarvis_user_id,
            benchmark,
            brain=brain,
            settings=settings,
            k=k,
            retrieval_only=retrieval_only,
            index_candidates=index_candidates,
        )


def _run(
    path: Path,
    k: int,
    out_json: Path,
    out_md: Path,
    *,
    retrieval_only: bool = False,
    index_candidates: bool = True,
) -> int:
    benchmark = bench.load(path)
    if not benchmark.approved:
        print(
            'No approved cases. Review the candidates and set "approved": true '
            "on the ones you accept — suggested questions are not ground truth.",
            file=sys.stderr,
        )
        return 1

    report = asyncio.run(
        _score(benchmark, k, retrieval_only=retrieval_only, index_candidates=index_candidates)
    )

    out_json.parent.mkdir(parents=True, exist_ok=True)
    out_json.write_text(
        json.dumps(report.as_dict(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )
    out_md.write_text(report.markdown(benchmark.approved), encoding="utf-8")

    print()
    print(report.markdown(benchmark.approved))
    print(f"JSON: {out_json}")
    print(f"Report: {out_md}")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="evals.rag", description=__doc__)
    parser.add_argument("--benchmark", type=Path, default=DEFAULT_PATH)
    sub = parser.add_subparsers(dest="command", required=True)

    suggest = sub.add_parser("suggest", help="draft candidate cases from your material")
    suggest.add_argument("--pages", type=int, default=14, help="pages to draw questions from")
    suggest.add_argument("--unanswerable", type=int, default=12)
    suggest.add_argument("--sheet", type=Path, default=DEFAULT_PATH.parent / "candidates-review.md")

    sub.add_parser("validate", help="check the benchmark file")

    run = sub.add_parser("run", help="score the approved cases")
    run.add_argument("-k", type=int, default=DEFAULT_K)
    run.add_argument(
        "--json", dest="out_json", type=Path, default=DEFAULT_PATH.parent / "results.json"
    )
    run.add_argument("--md", dest="out_md", type=Path, default=DEFAULT_PATH.parent / "results.md")
    run.add_argument(
        "--retrieval-only",
        action="store_true",
        help="score hit@k only; needs embeddings, not the model",
    )
    run.add_argument(
        "--scan-all",
        action="store_true",
        help="score every chunk instead of the index candidates (the pre-M8 path)",
    )

    args = parser.parse_args(argv)

    if args.command == "suggest":
        return _suggest(args.benchmark, args.pages, args.unanswerable, args.sheet)
    if args.command == "validate":
        return _validate(args.benchmark)
    return _run(
        args.benchmark,
        args.k,
        args.out_json,
        args.out_md,
        retrieval_only=args.retrieval_only,
        index_candidates=not args.scan_all,
    )


if __name__ == "__main__":
    raise SystemExit(main())
