"""His answers to the Dell's readings become the examples it reads with (2026-10-09)."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

from app.messages import learned
from app.messages.understand import UnderstandIn, _render

T0 = datetime(2026, 10, 9, 12, 0, tzinfo=UTC)


def _label(i: int, text: str, kind: str, accepted: bool) -> learned.LabelIn:
    return learned.LabelIn(
        message_id=f"m{i}",
        text=text,
        chat="c",
        kind=kind,
        accepted=accepted,
        at=T0 + timedelta(minutes=i),
    )


def test_one_answer_per_message_newest_wins_and_kept_bounded() -> None:
    rows = learned.merge([], [_label(1, "game kesho 1.30", "event", True)])
    rows = learned.merge(rows, [_label(1, "game kesho 1.30", "event", False)])
    assert len(rows) == 1
    assert rows[0]["accepted"] is False
    many = [_label(i, f"line {i}", "fyi", True) for i in range(learned.MAX_LABELS + 20)]
    assert len(learned.merge(rows, many)) == learned.MAX_LABELS


def test_the_nearest_answers_are_chosen_and_an_ignored_card_teaches_fyi() -> None:
    rows = learned.merge(
        [],
        [
            _label(1, "Movie night tonight 6pm SGT1 everyone welcome", "event", False),
            _label(2, "Game iko kesho 1.30 pitch", "event", True),
            _label(3, "Weekly fellowship 7pm BSR 302 join us", "event", False),
            _label(4, "Send the slides before Friday Brian", "task", True),
        ],
    )
    pairs = learned.examples(rows, "Movie night again tonight at 6pm", k=2)
    assert pairs[0] == ("Movie night tonight 6pm SGT1 everyone welcome", "fyi")
    assert len(pairs) == 2
    # A line is never its own example.
    assert all(
        t != "Game iko kesho 1.30 pitch"
        for t, _ in learned.examples(rows, "Game iko kesho 1.30 pitch")
    )


def test_the_prompt_carries_his_answers() -> None:
    body = UnderstandIn(
        text="Movie night tonight 6pm",
        conversation="Gamenights",
        sender="edd",
        group=True,
        at="2026-10-09T12:00",
        now="2026-10-09T12:00",
    )
    taught = learned.render([("Movie night tonight 6pm SGT1", "fyi")])
    prompt = _render(body, taught)
    assert "How Brian himself answered earlier lines like this one" in prompt
    assert '"Movie night tonight 6pm SGT1" -> fyi' in prompt
    assert learned.render([]) == ""
