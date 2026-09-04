"""Academic tools are registered with deterministic READ/WRITE policy tiers."""

from app.permissions.policy import Risk
from app.tools.registry import REGISTRY


def test_academic_tools_are_registered_with_expected_risks() -> None:
    expected = {
        "get_today_classes": Risk.READ,
        "get_next_class": Risk.READ,
        "get_upcoming_deadlines": Risk.READ,
        "add_course": Risk.WRITE,
        "add_timetable_event": Risk.WRITE,
        "record_assessment_score": Risk.WRITE,
        "list_topics": Risk.READ,
        "grade_calculator": Risk.READ,
    }

    assert {name: REGISTRY[name].policy.risk for name in expected} == expected
