"""Deterministic grade calculations: no LLM and no hidden weighting."""

from datetime import date

import pytest

from app.academics.service import calculate_grade_from_rows
from app.models import Assessment


def _assessment(weight: float, earned: float | None, maximum: float | None) -> Assessment:
    return Assessment(
        user_id="brian",
        course_id="course-1",
        kind="CAT",
        weight=weight,
        assessment_date=date(2026, 9, 1),
        earned=earned,
        max_score=maximum,
    )


def test_grade_calculator_matches_hand_calculation() -> None:
    rows = [_assessment(20, 16, 20), _assessment(20, 14, 20), _assessment(60, None, None)]

    result = calculate_grade_from_rows("course-1", rows, target_grades=(60, 80, 95))

    assert result.weight_assessed == 40
    assert result.weight_remaining == 60
    assert result.grade_points_earned == 30
    assert result.current_weighted_average == 75
    assert result.targets[0].required_score_on_remaining == 50
    assert result.targets[0].possible is True
    assert result.targets[1].required_score_on_remaining == pytest.approx(83.33, abs=0.01)
    assert result.targets[2].required_score_on_remaining == pytest.approx(108.33, abs=0.01)
    assert result.targets[2].possible is False


def test_grade_calculator_handles_no_scores() -> None:
    result = calculate_grade_from_rows(
        "course-1", [_assessment(100, None, None)], target_grades=(70,)
    )

    assert result.current_weighted_average is None
    assert result.weight_assessed == 0
    assert result.targets[0].required_score_on_remaining == 70
    assert result.targets[0].possible is True


def test_grade_calculator_rejects_over_assessed_course() -> None:
    with pytest.raises(ValueError, match="exceed 100"):
        calculate_grade_from_rows("course-1", [_assessment(60, 50, 50), _assessment(50, 50, 50)])
