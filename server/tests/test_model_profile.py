"""Profiles are the only sanctioned way to move roles between hosts."""

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.brain.model_config import ModelSpec
from app.models import Model
from scripts.model_profile import ROLES, apply_profile, load_profiles


def test_every_profile_covers_every_role() -> None:
    profiles = load_profiles()
    assert {"hosted", "local"} <= set(profiles)
    for name, rows in profiles.items():
        assert set(rows) == set(ROLES), name


def test_hosted_rows_are_hosted_and_local_text_rows_are_not() -> None:
    profiles = load_profiles()
    for role, spec in profiles["hosted"].items():
        assert not ModelSpec(spec["model_string"], spec["params"]).self_hosted, role
    for role, spec in profiles["local"].items():
        expected = role != "multimodal_ocr"  # a text model cannot read a photograph
        assert ModelSpec(spec["model_string"], spec["params"]).self_hosted is expected, role


async def test_applying_a_profile_moves_the_rows_and_is_idempotent(
    db_session: AsyncSession,
) -> None:
    profiles = load_profiles()
    changed = await apply_profile(db_session, profiles["local"])
    assert len(changed) == 4  # OCR is already where the local profile keeps it; reflect is new
    rows = {m.role: m for m in (await db_session.scalars(select(Model))).all()}
    assert rows["default"].params["api_base"]
    assert rows["extraction"].params["instructor_mode"] == "json_schema_mode"

    assert await apply_profile(db_session, profiles["local"]) == []

    back = await apply_profile(db_session, profiles["hosted"])
    assert len(back) == 4
    rows = {m.role: m for m in (await db_session.scalars(select(Model))).all()}
    assert rows["default"].params == {}
