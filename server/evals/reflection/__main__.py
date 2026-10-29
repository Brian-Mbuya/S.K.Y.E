"""The P4's reading of his days, measured (Brief v2, milestone 2: the reflection eval, 2026-10-14).

    uv run python -m evals.reflection validate
    uv run python -m evals.reflection export --out B:/JarvisAI/evals/digests.jsonl   # his real days
    uv run python -m evals.reflection run [--model <litellm string>] [--real <file>] [--repeat 3]

The synthetic days live beside this file (``fixtures.jsonl``). His real days are exported from the
Dell's ``day_digests`` to a file OUTSIDE the repo, as the message corpus is, and read from there;
what the model said about them is written next to that file, never into ``results.md``.
``--model`` overrides the reflect role's model string for the run only (its params stay: api_base,
instructor mode, think); the ``models`` rows are never edited. Opt-in, never on the push gate.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
from datetime import datetime
from pathlib import Path

from sqlalchemy import select

from app.brain.model_config import ModelSpec, load_models, resolve
from app.brain.provider import BrainProvider
from app.config import get_settings
from app.db import SessionLocal
from app.learning.reflect import ROLE, vouch
from app.models import DayDigest
from evals.reflection.runner import Card, loaded, read, render_markdown
from evals.reflection.score import check, fixture, load, score

RESULTS_MD = Path(__file__).parent / "results.md"
REPO = Path(__file__).resolve().parents[3]


def _outside_repo(path: Path) -> bool:
    try:
        path.resolve().relative_to(REPO)
    except ValueError:
        return True
    return False


def _validate() -> int:
    fixtures = load()
    problems = check(fixtures)
    for p in problems:
        print(f"  ! {p}")
    print(f"{len(fixtures)} days, {sum(bool(f.expect) for f in fixtures)} with a plain answer")
    return 1 if problems else 0


async def _export(out: Path) -> int:
    if not _outside_repo(out):
        print(f"refused: {out} is inside the repo; his days stay outside it")
        return 1
    settings = get_settings()
    async with SessionLocal() as session:
        rows = (
            (
                await session.execute(
                    select(DayDigest)
                    .where(DayDigest.user_id == settings.jarvis_user_id)
                    .order_by(DayDigest.day)
                )
            )
            .scalars()
            .all()
        )
    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps({"id": r.digest_id, "digest": r.payload}, ensure_ascii=False) + "\n")
    print(f"{len(rows)} days written to {out}")
    return 0


async def _run(model: str | None, real: Path | None, repeat: int, note: str) -> int:
    fixtures = load()
    if problems := check(fixtures):
        print("fixtures are not scoreable: " + "; ".join(problems))
        return 1
    days = list(fixtures)
    if real is not None:
        if not _outside_repo(real):
            print(f"refused: {real} is inside the repo")
            return 1
        text = real.read_text(encoding="utf-8")  # noqa: ASYNC240 - a CLI, once, before any call
        rows = [json.loads(x) for x in text.splitlines() if x.strip()]
        days += [fixture(r, real=True) for r in rows]
    settings = get_settings()
    async with SessionLocal() as session:
        models = await load_models(session, settings)
    spec = resolve(models, ROLE)
    if model:
        models = {**models, ROLE: ModelSpec(model, dict(spec.params))}
    used = resolve(models, ROLE).model_string
    brain = BrainProvider(models=models, api_key=settings.gemini_api_key)
    runs = []
    first = {}
    with Card() as card:
        for i in range(repeat):
            for f in days:
                r = await read(brain, f, ROLE)
                runs.append(r)
                first.setdefault(f.id, r)
                print(
                    f"{i + 1}/{repeat} {r.seconds:6.1f}s {f.id} {'FAILED' if r.raw is None else ''}"
                )
    size = loaded(used)
    scores = score(days, runs)
    samples = [(f, first[f.id]) for f in days if not f.real]
    md = render_markdown(used, datetime.now(), scores, card, size, samples, note)
    print(md)
    header = (
        "# The P4 reading his days\n\n"
        "Appended by `python -m evals.reflection run`. Metrics: `README.md` beside this file.\n\n"
    )
    prior = RESULTS_MD.read_text(encoding="utf-8") if RESULTS_MD.exists() else header
    RESULTS_MD.write_text(prior.rstrip() + "\n\n" + md + "\n", encoding="utf-8")
    if real is not None:
        said = real.with_name(f"reflections-{used.split('/')[-1].replace(':', '_')}.md")
        lines = [f"# {used} on his days — {datetime.now():%Y-%m-%d %H:%M}", ""]
        for f in days:
            if not f.real:
                continue
            r = first[f.id]
            if r.raw is None:
                lines.append(f"- {f.digest.day}: failed")
                continue
            summary, guesses = vouch(r.raw, f.digest)
            g = "; ".join(f"{q['key']} = {q['value']} ({q['because']})" for q in guesses)
            lines.append(f"- **{f.digest.day}**: {summary or '(nothing kept)'} — {g or 'no guess'}")
            lines.append(f"  - raw: {r.raw.summary}")
        said.write_text("\n".join(lines) + "\n", encoding="utf-8")
        print(f"his days, as read: {said}")
    return 0


def main(argv: list[str]) -> int:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(prog="evals.reflection")
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("validate")
    ex = sub.add_parser("export")
    ex.add_argument("--out", type=Path, required=True)
    run = sub.add_parser("run")
    run.add_argument("--model", default=None)
    run.add_argument("--real", type=Path, default=None, help="his exported days (outside the repo)")
    run.add_argument("--repeat", type=int, default=3)
    run.add_argument("--note", default="")
    args = parser.parse_args(argv)
    if args.cmd == "validate":
        return _validate()
    if args.cmd == "export":
        return asyncio.run(_export(args.out))
    return asyncio.run(_run(args.model, args.real, args.repeat, args.note))


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
