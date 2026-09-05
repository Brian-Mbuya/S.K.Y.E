"""Academic tools are registered with deterministic READ/WRITE policy tiers."""

from sqlalchemy.ext.asyncio import AsyncSession

from app.permissions.policy import Risk, TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import REGISTRY, ToolContext


def test_academic_tools_are_registered_with_expected_risks() -> None:
    expected = {
        "get_today_classes": Risk.READ,
        "get_next_class": Risk.READ,
        "get_class_schedule": Risk.READ,
        "get_upcoming_deadlines": Risk.READ,
        "add_course": Risk.WRITE,
        "add_timetable_event": Risk.WRITE,
        "record_assessment_score": Risk.WRITE,
        "list_topics": Risk.READ,
        "list_courses": Risk.READ,
        "grade_calculator": Risk.READ,
    }

    assert {name: REGISTRY[name].policy.risk for name in expected} == expected


async def test_list_courses_resolves_code_to_id(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    created = await execute_tool(
        "add_course",
        {"code": "cs 101", "title": "Intro", "semester": "2026-S1"},
        trust_context=TrustContext(),
        ctx=ctx,
    )
    assert created.status == "ok"

    listed = await execute_tool("list_courses", {}, trust_context=TrustContext(), ctx=ctx)
    assert listed.status == "ok"
    assert listed.content == [
        {"id": created.content["id"], "code": "CS 101", "title": "Intro", "semester": "2026-S1"}
    ]


async def test_get_class_schedule_resolves_name_and_filters_day(db_session: AsyncSession) -> None:
    ctx = ToolContext(session=db_session, user_id="brian")
    course = await execute_tool(
        "add_course",
        {"code": "COSC 464", "title": "Cryptography and Computer Security", "semester": "SEM1"},
        trust_context=TrustContext(),
        ctx=ctx,
    )
    course_id = course.content["id"]
    await execute_tool(
        "add_timetable_event",
        {
            "course_id": course_id,
            "weekday": 1,  # Tuesday
            "start_time": "10:00",
            "end_time": "11:00",
            "tz": "Africa/Nairobi",
            "venue": "LT1",
        },
        trust_context=TrustContext(),
        ctx=ctx,
    )

    # Resolve by course NAME (not code) — the reported timetable bug.
    by_name = await execute_tool(
        "get_class_schedule", {"course": "Cryptography"}, trust_context=TrustContext(), ctx=ctx
    )
    assert by_name.status == "ok"
    events = by_name.content["events"]
    assert len(events) == 1
    assert events[0]["course_code"] == "COSC 464"
    assert events[0]["weekday_name"] == "Tuesday"
    assert events[0]["start_time"] == "10:00"

    # Filter by a day the class isn't on -> authoritative "no record" + a note.
    monday = await execute_tool(
        "get_class_schedule",
        {"course": "Cryptography", "day": "Monday"},
        trust_context=TrustContext(),
        ctx=ctx,
    )
    assert monday.content["events"] == []
    assert "note" in monday.content

    # Matching by weekday name "tuesday" also works.
    by_day = await execute_tool(
        "get_class_schedule", {"day": "tuesday"}, trust_context=TrustContext(), ctx=ctx
    )
    assert len(by_day.content["events"]) == 1
