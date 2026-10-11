"""What Jarvis knows about Brian's world (2026-10-11): Swahili time and days, read by Python."""

from __future__ import annotations

import json
from datetime import date
from pathlib import Path

import pytest

from app.world import PRIMER, swahili_clock, swahili_day

CASES = Path(__file__).resolve().parents[2] / "shared" / "world" / "swahili_time.jsonl"


def _cases() -> list[dict[str, str | None]]:
    return [
        json.loads(line) for line in CASES.read_text(encoding="utf-8").splitlines() if line.strip()
    ]


@pytest.mark.parametrize("case", _cases(), ids=lambda c: str(c["text"]))
def test_swahili_clock_reads_the_shared_cases(case: dict[str, str | None]) -> None:
    assert swahili_clock(str(case["text"])) == case["time"], case.get("why")


def test_swahili_days_from_a_sunday() -> None:
    sunday = date(2026, 10, 11)
    assert swahili_day("tutaonana keshokutwa", sunday) == date(2026, 10, 13)
    assert swahili_day("ilikuwa jana", sunday) == date(2026, 10, 10)
    assert swahili_day("CAT ni Jumatano", sunday) == date(2026, 10, 14)
    assert swahili_day("Jumapili", sunday) == sunday
    assert swahili_day("kesho", sunday) is None  # kesho is the rules' own word, read elsewhere


def test_the_primer_knows_the_places_he_asked_about() -> None:
    for word in ("church", "Campus", "library", "gym", "M-Pesa", "Fuliza", "saa nane = 14:00"):
        assert word in PRIMER


def test_swahili_said_back_in_english_and_kept_out_of_titles() -> None:
    from app.world import in_english, without_when

    assert in_english("I will remind you to call mum kesho saa nane.") == (
        "I will remind you to call mum tomorrow at 14:00."
    )
    assert (
        in_english("Fellowship ni leo saa moja usiku, sir.") == "Fellowship ni today at 19:00, sir."
    )
    assert without_when("call mum kesho saa nane") == "call mum"
    assert without_when("Pay rent keshokutwa") == "Pay rent"
    # A duration is not a clock: "kwa saa moja" stays.
    assert in_english("Revise kwa saa moja") == "Revise kwa saa moja"
