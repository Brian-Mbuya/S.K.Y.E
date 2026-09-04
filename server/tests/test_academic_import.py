"""Timetable extraction previews require confirmation and are idempotent."""

import json
from typing import Any

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.api import (
    confirm_timetable_import,
    create_preview_token,
    decode_preview_token,
    structure_timetable,
)
from app.academics.schemas import (
    ExtractedTimetablePayload,
    TimetableRow,
)
from app.config import get_settings
from app.models import Course, TimetableEvent


def _row() -> TimetableRow:
    return TimetableRow(
        course_code="CSC 401",
        course_title="Artificial Intelligence",
        semester="Y4S1",
        lecturer="Dr. Njoroge",
        weekday=0,
        start_time="08:00",
        end_time="10:00",
        venue="Room 4",
        tz="Africa/Nairobi",
    )


class _FakeBrain:
    def __init__(self) -> None:
        self.calls = 0

    async def reason(
        self, messages: list[dict[str, Any]], **kwargs: Any
    ) -> ExtractedTimetablePayload:
        self.calls += 1
        assert kwargs["response_model"] is ExtractedTimetablePayload
        assert kwargs["role"] == "extraction"
        rows_json = json.dumps([_row().model_dump(mode="json")])
        return ExtractedTimetablePayload(rows_json=rows_json)


def test_provider_schema_stays_flat_and_portable() -> None:
    schema = json.dumps(ExtractedTimetablePayload.model_json_schema())

    assert "$defs" not in schema
    assert "minLength" not in schema
    assert "maxLength" not in schema
    assert "default" not in schema


async def test_structure_uses_one_model_call_and_does_not_write(
    db_session: AsyncSession,
) -> None:
    brain = _FakeBrain()

    result = await structure_timetable("Monday CSC 401 8-10 Room 4", brain)  # type: ignore[arg-type]

    assert brain.calls == 1
    assert result.rows[0].course_code == "CSC 401"
    assert (await db_session.scalar(select(func.count()).select_from(Course))) == 0
    assert (await db_session.scalar(select(func.count()).select_from(TimetableEvent))) == 0


def test_preview_token_is_bound_to_user() -> None:
    settings = get_settings()
    token = create_preview_token([_row()], "brian", settings)

    assert decode_preview_token(token, "brian", settings) == [_row()]

    try:
        decode_preview_token(token, "someone-else", settings)
    except ValueError as exc:
        assert "Invalid or expired" in str(exc)
    else:
        raise AssertionError("A different user must not confirm this preview")


async def test_confirm_inserts_once_and_replay_is_a_no_op(
    db_session: AsyncSession,
) -> None:
    first = await confirm_timetable_import(db_session, "brian", [_row()], "upload_123")
    await db_session.flush()
    second = await confirm_timetable_import(db_session, "brian", [_row()], "upload_123")

    assert first.imported == 1
    assert first.duplicate is False
    assert second.imported == 0
    assert second.duplicate is True
    assert second.event_ids == first.event_ids
    assert (await db_session.scalar(select(func.count()).select_from(Course))) == 1
    assert (await db_session.scalar(select(func.count()).select_from(TimetableEvent))) == 1
