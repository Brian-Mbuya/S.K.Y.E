"""Reversibility: soft deletion, the change log, and undo.

This is the protection that replaced confirmation prompts for routine edits, so
it has to actually work — including for the cascading case, where one Undo must
bring back everything a delete took with it.
"""

from datetime import UTC, date, datetime, time

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics import setup_service as svc
from app.models import Assessment, Course, TimetableEvent
from app.notifications.window import build_window

MONDAY = datetime(2026, 9, 7, 5, 0, tzinfo=UTC)


async def _semester(session: AsyncSession, user: str = "brian") -> None:
    await svc.upsert_profile(session, user, tz="Africa/Nairobi")
    await svc.upsert_semester(session, user, label="2026.1")


async def _unit_with_everything(session: AsyncSession, user: str = "brian") -> Course:
    await _semester(session, user)
    course = await svc.create_course(session, user, code="COSC 473", title="E-commerce")
    await svc.create_slots(
        session,
        user,
        course_id=course.id,
        weekdays=[0, 2],
        start_time=time(8, 0),
        end_time=time(10, 0),
    )
    await svc.create_assessment(
        session, user, course_id=course.id, kind="cat", assessment_date=date(2026, 10, 1)
    )
    return course


# --- soft deletion ---------------------------------------------------------


async def test_a_deleted_unit_is_hidden_not_destroyed(db_session: AsyncSession) -> None:
    course = await _unit_with_everything(db_session)
    await svc.delete_course(db_session, "brian", course.id)

    assert await svc.list_courses(db_session, "brian") == []
    # The row is still there, which is what makes undo possible.
    row = await db_session.get(Course, course.id)
    assert row is not None
    assert row.deleted_at is not None


async def test_a_deleted_unit_disappears_from_every_read(db_session: AsyncSession) -> None:
    """A hidden row that still answers queries is worse than a hard delete."""
    course = await _unit_with_everything(db_session)
    await svc.delete_course(db_session, "brian", course.id)
    await db_session.commit()

    assert await svc.list_courses(db_session, "brian") == []
    assert await svc.list_slots(db_session, "brian") == []
    assert await svc.list_assessments(db_session, "brian") == []
    with pytest.raises(svc.NotFound):
        await svc.resolve_course(db_session, "brian", "COSC 473")


async def test_a_deleted_class_stops_reminding(db_session: AsyncSession) -> None:
    """The failure that matters on the phone: an alarm for a class that is gone."""
    course = await _unit_with_everything(db_session)
    await db_session.commit()
    before = await build_window(db_session, "brian", days=7, now=MONDAY)
    assert [e for e in before["events"] if e["kind"] == "class_start"]

    await svc.delete_course(db_session, "brian", course.id)
    await db_session.commit()

    after = await build_window(db_session, "brian", days=7, now=MONDAY)
    assert [e for e in after["events"] if e["kind"] == "class_start"] == []
    assert [e for e in after["events"] if e["kind"] == "deadline"] == []


# --- undo ------------------------------------------------------------------


async def test_undo_restores_a_unit_and_everything_it_took_with_it(
    db_session: AsyncSession,
) -> None:
    """One Undo, not one per dependent record."""
    course = await _unit_with_everything(db_session)
    dependents, change = await svc.delete_course(db_session, "brian", course.id)
    assert dependents.slots == 2
    assert dependents.assessments == 1
    await db_session.commit()

    await svc.undo_change(db_session, "brian")
    await db_session.commit()

    assert [c.code for c in await svc.list_courses(db_session, "brian")] == ["COSC 473"]
    assert len(await svc.list_slots(db_session, "brian")) == 2
    assert len(await svc.list_assessments(db_session, "brian")) == 1
    assert change.summary == "Deleted COSC 473 (E-commerce)"


async def test_undo_brings_the_reminders_back(db_session: AsyncSession) -> None:
    course = await _unit_with_everything(db_session)
    await db_session.commit()
    await svc.delete_course(db_session, "brian", course.id)
    await db_session.commit()
    await svc.undo_change(db_session, "brian")
    await db_session.commit()

    window = await build_window(db_session, "brian", days=7, now=MONDAY)
    assert len([e for e in window["events"] if e["kind"] == "class_start"]) == 2


async def test_undo_reverses_a_create(db_session: AsyncSession) -> None:
    await _semester(db_session)
    await svc.create_course(db_session, "brian", code="TEMP", title="Typo")
    await db_session.commit()
    assert len(await svc.list_courses(db_session, "brian")) == 1

    await svc.undo_change(db_session, "brian")
    await db_session.commit()
    assert await svc.list_courses(db_session, "brian") == []


async def test_undo_restores_previous_values_of_an_edit(db_session: AsyncSession) -> None:
    course = await _unit_with_everything(db_session)
    slot = (await svc.list_slots(db_session, "brian"))[0][0]
    await svc.update_slot(
        db_session, "brian", slot.id, weekday=4, start_time=time(14, 0), end_time=time(16, 0)
    )
    await db_session.commit()

    moved = await db_session.get(TimetableEvent, slot.id)
    assert moved is not None and moved.weekday == 4

    await svc.undo_change(db_session, "brian")
    await db_session.commit()

    restored = await db_session.get(TimetableEvent, slot.id)
    assert restored is not None
    assert restored.weekday == 0
    assert restored.start_time == time(8, 0)
    assert restored.end_time == time(10, 0)
    assert course.id == restored.course_id


async def test_undo_takes_the_most_recent_change(db_session: AsyncSession) -> None:
    """Several changes in one turn share a transaction timestamp, so ordering
    cannot rely on the database default."""
    await _semester(db_session)
    await svc.create_course(db_session, "brian", code="AAA", title="First")
    await svc.create_course(db_session, "brian", code="ZZZ", title="Second")
    await db_session.commit()

    latest = await svc.last_undoable_change(db_session, "brian")
    assert latest is not None
    assert "ZZZ" in latest.summary

    await svc.undo_change(db_session, "brian")
    await db_session.commit()
    assert [c.code for c in await svc.list_courses(db_session, "brian")] == ["AAA"]


async def test_changes_within_one_clock_tick_still_order_by_when_they_happened(
    db_session: AsyncSession, monkeypatch: pytest.MonkeyPatch
) -> None:
    """Windows' clock ticks at ~16 ms, so a burst of edits reads one instant.
    The last one written must still be the last one undone — not whichever
    drew the larger uuid."""
    frozen = datetime(2026, 9, 15, 9, 0, tzinfo=UTC)

    class StuckClock(datetime):
        @classmethod
        def now(cls, tz=None):  # type: ignore[override]
            return frozen

    monkeypatch.setattr(svc, "datetime", StuckClock)
    await _semester(db_session)
    await svc.create_course(db_session, "brian", code="AAA", title="First")
    await svc.create_course(db_session, "brian", code="BBB", title="Second")
    await svc.create_course(db_session, "brian", code="ZZZ", title="Third")
    await db_session.commit()

    history = await svc.recent_changes(db_session, "brian")
    assert [row.summary for row in history[:3]] == [
        "Added ZZZ (Third)",
        "Added BBB (Second)",
        "Added AAA (First)",
    ]
    stamps = [row.created_at for row in history]
    assert stamps == sorted(stamps, reverse=True) and len(set(stamps)) == len(stamps)


async def test_a_change_cannot_be_undone_twice(db_session: AsyncSession) -> None:
    await _semester(db_session)
    await svc.create_course(db_session, "brian", code="TEMP")
    await db_session.commit()
    entry = await svc.undo_change(db_session, "brian")
    await db_session.commit()

    with pytest.raises(svc.Conflict):
        await svc.undo_change(db_session, "brian", entry.id)


async def test_undo_with_nothing_to_undo_says_so(db_session: AsyncSession) -> None:
    with pytest.raises(svc.NotFound):
        await svc.undo_change(db_session, "brian")


async def test_undo_cannot_reach_another_users_change(db_session: AsyncSession) -> None:
    await _semester(db_session, "brian")
    await svc.create_course(db_session, "brian", code="MINE")
    await db_session.commit()
    entry = await svc.last_undoable_change(db_session, "brian")
    assert entry is not None

    with pytest.raises(svc.NotFound):
        await svc.undo_change(db_session, "someone-else", entry.id)
    assert len(await svc.list_courses(db_session, "brian")) == 1


# --- the audit trail -------------------------------------------------------


async def test_every_mutation_is_recorded_in_the_users_language(
    db_session: AsyncSession,
) -> None:
    course = await _unit_with_everything(db_session)
    await svc.delete_course(db_session, "brian", course.id)
    await db_session.commit()

    history = await svc.recent_changes(db_session, "brian", limit=10)
    summaries = [row.summary for row in history]

    assert summaries[0] == "Deleted COSC 473 (E-commerce)"
    assert any("Added COSC 473" in s for s in summaries)
    assert any("Monday, Wednesday" in s for s in summaries)
    # Newest first, and each carries how it was made.
    assert history[0].action == "delete"
    assert {row.source for row in history} == {"chat"}


async def test_the_source_of_a_change_is_recorded(db_session: AsyncSession) -> None:
    """Setup and chat write the same rows; the log says which did it."""
    await _semester(db_session)
    course = await svc.create_course(db_session, "brian", code="COSC 473", source="setup")
    await db_session.commit()

    entry = await svc.last_undoable_change(db_session, "brian")
    assert entry is not None and entry.source == "setup"
    assert course.code == "COSC 473"


async def test_deleted_rows_do_not_block_recreating_the_same_code(
    db_session: AsyncSession,
) -> None:
    """A soft delete must not leave a unique constraint holding the name."""
    await _semester(db_session)
    course = await svc.create_course(db_session, "brian", code="COSC 473")
    await svc.delete_course(db_session, "brian", course.id)
    await db_session.commit()

    again = await svc.create_course(db_session, "brian", code="COSC 473")
    await db_session.commit()
    assert again.id != course.id
    assert [c.code for c in await svc.list_courses(db_session, "brian")] == ["COSC 473"]


async def test_assessments_and_slots_are_soft_deleted_individually(
    db_session: AsyncSession,
) -> None:
    course = await _unit_with_everything(db_session)
    item = (await svc.list_assessments(db_session, "brian"))[0][0]
    await svc.delete_assessment(db_session, "brian", item.id)
    await db_session.commit()

    assert await svc.list_assessments(db_session, "brian") == []
    row = await db_session.get(Assessment, item.id)
    assert row is not None and row.deleted_at is not None

    await svc.undo_change(db_session, "brian")
    await db_session.commit()
    assert len(await svc.list_assessments(db_session, "brian")) == 1
    assert course.id


async def test_the_change_log_survives_the_undo(db_session: AsyncSession) -> None:
    """History is an audit trail, so undoing marks the entry rather than
    deleting it."""
    from app.models import ChangeLog

    await _semester(db_session)
    await svc.create_course(db_session, "brian", code="TEMP")
    await db_session.commit()
    await svc.undo_change(db_session, "brian")
    await db_session.commit()

    rows = (await db_session.scalars(select(ChangeLog))).all()
    assert len(rows) == 2  # the semester and the unit
    undone = [r for r in rows if r.undone_at is not None]
    assert len(undone) == 1
    assert "TEMP" in undone[0].summary
