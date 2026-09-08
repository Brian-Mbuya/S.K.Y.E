"""Jarvis as an assistant, not a form: onboarding, sync signalling, injection.

These cover the product rules that the tool layer alone cannot express — what
the model is told, what the client is told to re-sync, and what an attached
document is still allowed to make happen.
"""

from datetime import date, time

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics import setup_service as svc
from app.chat import _ACADEMIC_WRITE_TOOLS, _onboarding_steer


async def _seed(session: AsyncSession, user_id: str = "brian", *, full: bool = True) -> None:
    await svc.upsert_profile(session, user_id, tz="Africa/Nairobi")
    await svc.upsert_semester(session, user_id, label="2026.1")
    course = await svc.create_course(session, user_id, code="COSC 464", title="Cryptography")
    if full:
        await svc.create_slots(
            session,
            user_id,
            course_id=course.id,
            weekdays=[0],
            start_time=time(8, 0),
            end_time=time(10, 0),
        )
    await session.commit()


# --- onboarding steer ------------------------------------------------------


async def test_a_brand_new_user_is_guided_from_the_first_step(
    db_session: AsyncSession,
) -> None:
    state = await svc.onboarding_state(db_session, "brian")
    steer = _onboarding_steer(state)

    assert "SETUP IS INCOMPLETE" in steer
    assert "nothing yet" in steer
    assert "timezone" in steer
    # One question at a time, and never a redirect to the form.
    assert "one thing at a time" in steer
    assert "form" in steer


async def test_the_steer_never_asks_for_what_is_already_recorded(
    db_session: AsyncSession,
) -> None:
    """Onboarding is derived from the rows, so Setup and chat share progress."""
    await svc.upsert_profile(db_session, "brian", tz="Africa/Nairobi")
    await svc.upsert_semester(db_session, "brian", label="2026.1")
    await db_session.commit()

    steer = _onboarding_steer(await svc.onboarding_state(db_session, "brian"))

    assert "Already recorded: timezone, current semester" in steer
    # Still needed: units, then the timetable — not the timezone again.
    still_needed = steer.split("Still needed, in order:")[1]
    assert "units" in still_needed
    assert "timezone" not in still_needed


async def test_a_finished_setup_produces_no_steer(db_session: AsyncSession) -> None:
    """Once the semester is in, Jarvis stops onboarding and just helps."""
    await _seed(db_session)
    assert _onboarding_steer(await svc.onboarding_state(db_session, "brian")) == ""


async def test_onboarding_state_tracks_each_step(db_session: AsyncSession) -> None:
    assert (await svc.onboarding_state(db_session, "brian")).next_step == "timezone"

    await svc.upsert_profile(db_session, "brian", tz="Africa/Nairobi")
    assert (await svc.onboarding_state(db_session, "brian")).next_step == "semester"

    await svc.upsert_semester(db_session, "brian", label="2026.1")
    assert (await svc.onboarding_state(db_session, "brian")).next_step == "units"

    course = await svc.create_course(db_session, "brian", code="COSC 464")
    assert (await svc.onboarding_state(db_session, "brian")).next_step == "timetable"

    await svc.create_slots(
        db_session,
        "brian",
        course_id=course.id,
        weekdays=[0],
        start_time=time(8, 0),
        end_time=time(10, 0),
    )
    state = await svc.onboarding_state(db_session, "brian")
    assert state.next_step is None
    assert state.complete is True


# --- cache and reminder consistency ---------------------------------------


def test_every_academic_write_tool_signals_a_resync() -> None:
    """A chat command must not update Postgres while Today and the armed
    reminders stay stale. Any tool that can change device-visible state has to
    appear in the set the response reports back."""
    import app.academics.assistant_tools  # noqa: F401  -- ensure registration
    from app.permissions.policy import Risk
    from app.tools.registry import REGISTRY

    academic = {
        name
        for name, spec in REGISTRY.items()
        if spec.func.__module__ == "app.academics.assistant_tools"
        and spec.policy.risk is not Risk.READ
    }
    missing = academic - _ACADEMIC_WRITE_TOOLS
    assert not missing, f"these change academic data but never trigger a sync: {missing}"


async def test_a_write_changes_what_the_reminder_window_produces(
    db_session: AsyncSession,
) -> None:
    """The window is computed from the database, so a tool write is visible to
    the next device sync without any parallel cache to invalidate."""
    from datetime import UTC, datetime

    from app.notifications.window import build_window

    await _seed(db_session, full=False)
    monday = datetime(2026, 9, 7, 5, 0, tzinfo=UTC)

    before = await build_window(db_session, "brian", days=7, now=monday)
    assert [e for e in before["events"] if e["kind"] == "class_start"] == []

    course = (await svc.list_courses(db_session, "brian"))[0]
    await svc.create_slots(
        db_session,
        "brian",
        course_id=course.id,
        weekdays=[2],
        start_time=time(14, 0),
        end_time=time(16, 0),
    )
    await db_session.commit()

    after = await build_window(db_session, "brian", days=7, now=monday)
    classes = [e for e in after["events"] if e["kind"] == "class_start"]
    assert len(classes) == 1
    assert "COSC 464" in classes[0]["title"]


async def test_deleting_a_unit_removes_its_reminders(db_session: AsyncSession) -> None:
    """Stale alarms are the failure mode that matters: a deleted class must
    stop reminding."""
    from datetime import UTC, datetime

    from app.notifications.window import build_window

    await _seed(db_session)
    monday = datetime(2026, 9, 7, 5, 0, tzinfo=UTC)
    assert [
        e
        for e in (await build_window(db_session, "brian", days=7, now=monday))["events"]
        if e["kind"] == "class_start"
    ]

    course = (await svc.list_courses(db_session, "brian"))[0]
    _dependents, _change = await svc.delete_course(db_session, "brian", course.id)
    await db_session.commit()

    after = await build_window(db_session, "brian", days=7, now=monday)
    assert [e for e in after["events"] if e["kind"] == "class_start"] == []


# --- untrusted documents ---------------------------------------------------


async def test_an_attachment_does_not_escalate_the_users_own_edits(
    db_session: AsyncSession,
) -> None:
    """Having a file open must not change what the user is allowed to do.

    Only *content* from that file is untrusted. The person typing is still the
    authority, so their edits apply as normal — and stay reversible and
    audited, which is what actually protects the data.
    """
    from app.permissions.policy import TrustContext
    from app.tools.executor import execute_tool
    from app.tools.registry import ToolContext

    await _seed(db_session)
    ctx = ToolContext(session=db_session, user_id="brian")
    tainted = TrustContext(untrusted=True)

    listed = await execute_tool("list_units", {}, trust_context=tainted, ctx=ctx)
    assert listed.status == "ok"

    write = await execute_tool("create_unit", {"code": "COSC 999"}, trust_context=tainted, ctx=ctx)
    assert write.status == "ok", "a file in the chat must not block the user's own edit"

    # Every such change is recorded and reversible, which is the safety net.
    change = await svc.last_undoable_change(db_session, "brian")
    assert change is not None
    assert "COSC 999" in change.summary

    await svc.undo_change(db_session, "brian")
    assert "COSC 999" not in [c.code for c in await svc.list_courses(db_session, "brian")]


async def test_a_cascading_delete_still_asks_even_when_the_user_typed_it(
    db_session: AsyncSession,
) -> None:
    """Reversibility covers mistakes; confirmation covers the ones that would
    be tedious to reverse and easy to regret."""
    from app.permissions.policy import TrustContext
    from app.tools.executor import execute_tool
    from app.tools.registry import ToolContext

    await _seed(db_session)  # COSC 464 with one timetable slot
    ctx = ToolContext(session=db_session, user_id="brian")

    result = await execute_tool(
        "delete_unit", {"unit": "COSC 464"}, trust_context=TrustContext(), ctx=ctx
    )
    assert result.status == "confirmation_required"
    # The question names the real consequence rather than being generic.
    assert "timetable slot" in result.content
    assert len(await svc.list_courses(db_session, "brian")) == 1


# --- deterministic answers -------------------------------------------------


@pytest.mark.parametrize("days,expected", [(7, 1), (1, 0)])
async def test_upcoming_deadlines_are_a_query_not_a_guess(
    db_session: AsyncSession, days: int, expected: int
) -> None:
    from datetime import UTC, datetime

    from app.academics.service import upcoming_deadlines

    await _seed(db_session)
    course = (await svc.list_courses(db_session, "brian"))[0]
    await svc.create_assessment(
        db_session,
        "brian",
        course_id=course.id,
        kind="cat",
        assessment_date=date(2026, 9, 11),
    )
    await db_session.commit()

    rows = await upcoming_deadlines(
        db_session, "brian", days=days, now=datetime(2026, 9, 7, 5, 0, tzinfo=UTC)
    )
    assert len(rows) == expected
