"""Plans agreed in a one-to-one chat (2026-10-27): what the model says, what Python lets through."""

from __future__ import annotations

from app.messages.plans import ChatLine, PlanIn, PlanOut, hours_said, vouch

NOW = "2026-10-27T21:40:00+03:00"


def chat(*lines: tuple[str, str, str], who: str = "Peggy") -> PlanIn:
    return PlanIn(
        chat=who,
        now=NOW,
        lines=[ChatLine(who=w, text=t, at=f"2026-10-27T{at}:00+03:00") for at, w, t in lines],
    )


PEGGY = chat(
    ("20:57", "You", "Uko home saa ngapi?"),
    ("21:02", "Peggy", "Morning hours"),
    ("21:03", "Peggy", "Ju afterwards me hukuja kwa Linda"),
    ("21:22", "You", "Nice, then I'll pass by at around 9am for breakfast"),
    ("21:35", "Peggy", "Who wakes up at nine"),
)

# What the phone usually sees: his own lines never reach it, only hers.
PEGGY_THEIRS = chat(
    ("21:02", "Peggy", "Morning hours"),
    ("21:03", "Peggy", "Ju afterwards me hukuja kwa Linda"),
    ("21:35", "Peggy", "Who wakes up at nine"),
)


def test_the_peggy_breakfast_is_tomorrow_at_nine() -> None:
    out = PlanOut(
        has_plan=True,
        title="Breakfast at Peggy's",
        clock="09:00",
        day="",
        evidence="Nice, then I'll pass by at around 9am for breakfast",
        confidence=0.8,
    )
    plan = vouch(out, PEGGY)
    assert plan is not None
    assert plan["at"].startswith("2026-10-28T09:00")
    assert plan["title"] == "Breakfast at Peggy's"
    assert plan["with"] == "Peggy"


def test_her_lines_alone_still_make_the_morning_visit_but_not_the_breakfast() -> None:
    out = PlanOut(has_plan=True, title="Breakfast at Peggy's", clock="09:00", confidence=0.7)
    plan = vouch(out, PEGGY_THEIRS)
    assert plan is not None
    assert plan["at"].startswith("2026-10-28T09:00")
    # "breakfast" is in none of her words: the title keeps only what the lines back.
    assert plan["title"] == "See Peggy"


def test_a_time_the_lines_never_said_is_refused() -> None:
    out = PlanOut(has_plan=True, title="Lunch", clock="13:00", confidence=0.9)
    assert vouch(out, PEGGY) is None


def test_no_plan_unsure_or_no_time_makes_nothing() -> None:
    assert vouch(PlanOut(has_plan=False, clock="09:00", confidence=0.9), PEGGY) is None
    assert vouch(PlanOut(has_plan=True, clock="09:00", confidence=0.4), PEGGY) is None
    assert vouch(PlanOut(has_plan=True, clock="", confidence=0.9), PEGGY) is None


def test_a_day_word_wins_over_the_next_time_round() -> None:
    kevin = chat(
        ("18:10", "Kevin", "Uko free Thursday?"),
        ("18:13", "Kevin", "Poa tukutane town saa nane"),
        who="Kevin",
    )
    plan = vouch(
        PlanOut(has_plan=True, title="Meet Kevin in town", clock="14:00", confidence=0.85), kevin
    )
    assert plan is not None
    assert plan["at"].startswith("2026-10-29T14:00")
    assert plan["title"] == "Meet Kevin in town"


def test_a_plan_more_than_a_week_off_or_gone_is_refused() -> None:
    late = chat(("21:30", "Mum", "Ring me at 9pm today"), who="Mum")
    assert (
        vouch(
            PlanOut(has_plan=True, title="Ring Mum", clock="21:00", day="today", confidence=0.9),
            late,
        )
        is None
    )


def test_hours_said_reads_clocks_words_and_swahili() -> None:
    assert 9 in hours_said("around 9am")
    assert 9 in hours_said("who wakes up at nine")
    assert 21 in hours_said("at 21:00")
    assert 14 in hours_said("tukutane saa nane")
    assert 9 in hours_said("saa tatu asubuhi")
