"""Move the brain between named profiles: where each role runs.

    uv run python -m scripts.model_profile              # show the table
    uv run python -m scripts.model_profile hosted       # every role on Gemini
    uv run python -m scripts.model_profile local        # text roles on Ollama

Profiles are data (`model_profiles.json`), never Python: the same rule that
keeps model strings out of app/. Applying one upserts the `models` rows by
role and prints what changed; a running server picks the rows up on its next
call because the provider reads them per request. Nothing else moves — the
embedding model is an environment setting, not a role.
"""

from __future__ import annotations

import asyncio
import json
import sys
from pathlib import Path
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Model

PROFILES = Path(__file__).with_name("model_profiles.json")
# reflect (Brief v2, 2026-10-14): the P4 reading his queued days; a copy of default.
ROLES = ("default", "cheap", "extraction", "multimodal_ocr", "reflect")


def load_profiles(path: Path = PROFILES) -> dict[str, dict[str, dict[str, Any]]]:
    raw = json.loads(path.read_text(encoding="utf-8"))
    profiles: dict[str, dict[str, dict[str, Any]]] = {}
    for name, rows in raw.items():
        if name.startswith("_"):
            continue
        profiles[name] = {role: spec for role, spec in rows.items() if not role.startswith("_")}
    return profiles


async def apply_profile(session: AsyncSession, rows: dict[str, dict[str, Any]]) -> list[str]:
    """Upsert one row per role. Returns one line per role that changed."""
    existing = {m.role: m for m in (await session.scalars(select(Model))).all()}
    changed: list[str] = []
    for role, spec in rows.items():
        model = existing.get(role)
        before = (model.model_string, model.params) if model else None
        after = (spec["model_string"], spec.get("params", {}))
        if before == after:
            continue
        if model is None:
            model = Model(role=role)
            session.add(model)
        model.model_string = spec["model_string"]
        model.params = dict(spec.get("params", {}))
        model.notes = spec.get("notes")
        was = before[0] if before else "(none)"
        changed.append(f"{role:15} {was}  ->  {after[0]}")
    await session.flush()
    return changed


async def show(session: AsyncSession) -> list[str]:
    rows = (await session.scalars(select(Model).order_by(Model.role))).all()
    lines = []
    for m in rows:
        where = "self-hosted" if m.params.get("api_base") else "hosted"
        lines.append(f"{m.role:15} {m.model_string:32} {where:12} {m.notes or ''}")
    return lines


async def main(argv: list[str]) -> int:
    from app.db import SessionLocal

    profiles = load_profiles()
    if len(argv) > 1:
        name = argv[1]
        if name not in profiles:
            print(f"unknown profile {name!r}; known: {', '.join(sorted(profiles))}")
            return 2
    async with SessionLocal() as session:
        if len(argv) > 1:
            changed = await apply_profile(session, profiles[argv[1]])
            await session.commit()
            print("\n".join(changed) if changed else "already on that profile")
            print()
        print("\n".join(await show(session)))
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main(sys.argv)))
