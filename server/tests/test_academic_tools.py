"""Academic tools are registered with deterministic READ/WRITE policy tiers."""

from sqlalchemy.ext.asyncio import AsyncSession

from app.permissions.policy import Risk, TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import REGISTRY, ToolContext


def test_academic_tools_are_registered_with_expected_risks() -> None:
    expected = {
        "get_today_classes": Risk.READ,
        "get_next_class": Risk.READ,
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
