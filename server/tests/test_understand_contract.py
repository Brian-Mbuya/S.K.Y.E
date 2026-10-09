"""Dual brain M1 (2026-10-09): the Dell's reader matches shared/contracts/understand.v1.json,
and the golden set's scorer scores what it says it scores."""

import json
from pathlib import Path

from app.messages.understand import KINDS, MessageReading, UnderstandIn
from evals.messages.benchmark import Reading, check, load, score

CONTRACT = Path(__file__).resolve().parents[2] / "shared" / "contracts" / "understand.v1.json"


def test_the_reader_keeps_the_contract() -> None:
    c = json.loads(CONTRACT.read_text(encoding="utf-8"))
    assert c["contract"] == "understand/1"
    assert list(KINDS) == c["kinds"]
    assert set(c["phone_labels"]["kinds"]) <= set(c["kinds"])
    assert set(UnderstandIn.model_fields) == set(c["UnderstandIn"])
    # The model is asked for every output field the phone reads, bar the Dell's own "skipped".
    reading = set(MessageReading.model_fields) - {"meaning"}
    assert reading == set(c["UnderstandOut"]) - {"skipped"}


def test_the_golden_set_is_well_formed_and_scored_as_documented() -> None:
    cases = load()
    assert check(cases) == []
    first = cases[0]
    right = Reading(kind=first.kinds[0], confidence=0.6, unit=first.expect["unit"])
    wrong = Reading(kind="event", confidence=0.6)
    s = score([first], {first.id: right})["all"]
    assert (s.kind_right, s.wrong_confident) == (1, 0)
    s = score([first], {first.id: wrong})["all"]
    assert (s.kind_right, s.wrong_confident) == (0, 1)
    # A wrong "fyi", or a reading too unsure to act on, is not wrong-and-confident.
    s = score([first], {first.id: Reading(kind="fyi", confidence=0.9)})["all"]
    assert s.wrong_confident == 0
    s = score([first], {first.id: Reading(kind="event", confidence=0.3)})["all"]
    assert (s.wrong_confident, s.abstained) == (0, 1)
