"""Academic tools: registered tiers, name resolution, and safe writes.

These tools are the only way the model touches academic data. What matters is
that they resolve what a person said to exactly one record, refuse to guess,
and carry the right risk tier — the executor does the rest.
"""

from sqlalchemy.ext.asyncio import AsyncSession

from app.permissions.policy import Risk, TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import REGISTRY, ToolContext


async def _run(ctx: ToolContext, name: str, args: dict | None = None):
    return await execute_tool(name, args or {}, trust_context=TrustContext(), ctx=ctx)


async def _semester(ctx: ToolContext, label: str = "2026.1"):
    result = await _run(ctx, "set_current_semester", {"label": label})
    assert result.status == "ok", result.content
    return result


async def _unit(ctx: ToolContext, code: str, title: str = ""):
    result = await _run(ctx, "create_unit", {"code": code, "title": title})
    assert result.status == "ok", result.content
    return result.content


def test_academic_tools_are_registered_with_expected_risks() -> None:
    """Tiers describe capability. Impact is judged per call, not per tool."""
    expected = {
        # reads
        "get_today_classes": Risk.READ,
        "get_next_class": Risk.READ,
        "get_class_schedule": Risk.READ,
        "get_upcoming_deadlines": Risk.READ,
        "list_topics": Risk.READ,
        "grade_calculator": Risk.READ,
        "get_academic_profile": Risk.READ,
        "list_semesters": Risk.READ,
        "get_current_semester": Risk.READ,
        "list_units": Risk.READ,
        "list_timetable": Risk.READ,
        "list_deadlines": Risk.READ,
        "preview_delete_unit": Risk.READ,
        "get_setup_state": Risk.READ,
        # reversible writes
        "set_academic_profile": Risk.WRITE,
        "set_current_semester": Risk.WRITE,
        "create_unit": Risk.WRITE,
        "update_unit": Risk.WRITE,
        "add_class": Risk.WRITE,
        "move_class": Risk.WRITE,
        "add_deadline": Risk.WRITE,
        "update_deadline": Risk.WRITE,
        "record_assessment_score": Risk.WRITE,
        # Deletes are soft and logged, so they are reversible writes. A
        # cascading one still asks, but that decision belongs to the call, not
        # the tier.
        "delete_unit": Risk.WRITE,
        "delete_class": Risk.WRITE,
        "delete_deadline": Risk.WRITE,
        "undo_last_change": Risk.WRITE,
        "list_recent_changes": Risk.READ,
    }

    assert {name: REGISTRY[name].policy.risk for name in expected} == expected


def test_no_tool_writes_academic_rows_outside_the_service_layer() -> None:
    """One implementation of academic CRUD, shared with the Setup endpoints."""
    import inspect

    import app.academics.assistant_tools as tools

    source = inspect.getsource(tools)
    assert "session.add(" not in source
    assert "session.execute(" not in source


# --- resolution ------------------------------------------------------------


async def test_a_unit_can_be_named_the_way_a_person_would(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    created = await _unit(ctx, "COSC 464", "Cryptography and Computer Security")

    listed = await _run(ctx, "list_units")
    assert listed.status == "ok"
    assert [row["code"] for row in listed.content] == ["COSC 464"]

    # By title, by code, and by a code written without its space.
    for name in ("Cryptography and Computer Security", "COSC 464", "cosc464"):
        result = await _run(ctx, "list_timetable", {"unit": name})
        assert result.status == "ok", f"{name}: {result.content}"

    assert created["id"]


async def test_an_ambiguous_name_asks_instead_of_guessing(db_session: AsyncSession) -> None:
    """Guessing here would silently edit the wrong class."""
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    await _unit(ctx, "COSC 461", "Compiler Design")
    await _unit(ctx, "COSC 462", "Compiler Construction")

    result = await _run(ctx, "list_timetable", {"unit": "Compiler"})
    assert result.status == "error"
    assert "more than one" in result.content["error"].lower()
    assert len(result.content["candidates"]) == 2


async def test_an_unknown_unit_is_reported_not_invented(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    result = await _run(
        ctx,
        "add_class",
        {"unit": "Astrophysics", "days": ["monday"], "start_time": "08:00", "end_time": "10:00"},
    )
    assert result.status == "error"
    assert "no unit matches" in result.content["error"].lower()


# --- writes ----------------------------------------------------------------


async def test_a_class_is_added_for_every_day_it_meets(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    await _unit(ctx, "COSC 464", "Cryptography")

    result = await _run(
        ctx,
        "add_class",
        {
            "unit": "Cryptography",
            "days": ["monday", "wednesday"],
            "start_time": "08:00",
            "end_time": "10:00",
            "venue": "Lab 4",
        },
    )
    assert result.status == "ok", result.content
    assert [slot["day"] for slot in result.content["slots"]] == ["Monday", "Wednesday"]
    assert all(slot["venue"] == "Lab 4" for slot in result.content["slots"])


async def test_a_class_can_be_moved(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    await _unit(ctx, "COSC 464", "Cryptography")
    await _run(
        ctx,
        "add_class",
        {"unit": "Cryptography", "days": ["monday"], "start_time": "08:00", "end_time": "10:00"},
    )

    moved = await _run(
        ctx,
        "move_class",
        {"unit": "Cryptography", "day": "monday", "to_day": "tuesday", "to_start_time": "10:00"},
    )
    assert moved.status == "ok", moved.content
    assert moved.content["before"]["day"] == "Monday"
    assert moved.content["after"]["day"] == "Tuesday"
    assert moved.content["after"]["start_time"] == "10:00"


async def test_a_deadline_records_without_a_weight(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    await _unit(ctx, "COSC 464", "Cryptography")

    result = await _run(
        ctx,
        "add_deadline",
        {"unit": "COSC 464", "kind": "cat", "date": "2026-09-22", "due_time": "09:00"},
    )
    assert result.status == "ok", result.content
    assert result.content["weight"] is None
    assert result.content["due_time"] == "09:00"


async def test_a_unit_cannot_be_created_without_a_semester(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    result = await _run(ctx, "create_unit", {"code": "COSC 464"})
    assert result.status == "error"
    assert "semester" in result.content["error"].lower()


# --- destructive -----------------------------------------------------------


async def test_deleting_a_unit_is_previewable_before_it_happens(
    db_session: AsyncSession,
) -> None:
    """The user should hear "that also removes 2 classes", not just "delete?"."""
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    await _unit(ctx, "CS101", "Test data")
    await _run(
        ctx,
        "add_class",
        {"unit": "CS101", "days": ["monday", "friday"], "start_time": "09:00", "end_time": "11:00"},
    )
    await _run(ctx, "add_deadline", {"unit": "CS101", "kind": "cat", "date": "2026-10-01"})

    preview = await _run(ctx, "preview_delete_unit", {"unit": "CS101"})
    assert preview.status == "ok"
    assert preview.content["timetable_slots"] == 2
    assert preview.content["assessments"] == 1
    assert preview.content["destructive"] is True

    # Preview is a READ: it must not have deleted anything.
    assert (await _run(ctx, "list_units")).content != []


async def test_deleting_a_unit_needs_confirmation_and_reports_what_went(
    db_session: AsyncSession,
) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    await _semester(ctx)
    await _unit(ctx, "CS101", "Test data")
    await _run(
        ctx,
        "add_class",
        {"unit": "CS101", "days": ["monday"], "start_time": "09:00", "end_time": "11:00"},
    )

    parked = await _run(ctx, "delete_unit", {"unit": "CS101"})
    assert parked.status == "confirmation_required"
    assert parked.pending_action_id is not None
    assert (await _run(ctx, "list_units")).content != []  # still there

    from app.actions import approve_pending
    from app.config import get_settings

    approved = await approve_pending(
        db_session,
        parked.pending_action_id,
        user_id="brian",
        settings=get_settings(),
    )
    assert approved.status == "approved", approved.content
    assert approved.content["timetable_slots_removed"] == 1
    assert (await _run(ctx, "list_units")).content == []


# --- isolation -------------------------------------------------------------


async def test_tools_never_reach_another_users_records(db_session: AsyncSession) -> None:
    owner = ToolContext(session=db_session, user_id="brian")
    await _semester(owner)
    await _unit(owner, "COSC 464", "Cryptography")

    intruder = ToolContext(session=db_session, user_id="someone-else")
    assert (await _run(intruder, "list_units")).content == []

    result = await _run(intruder, "update_unit", {"unit": "COSC 464", "title": "Hijacked"})
    assert result.status == "error"
    assert "no unit matches" in result.content["error"].lower()
