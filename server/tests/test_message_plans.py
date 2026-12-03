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


def test_a_bare_clock_is_the_next_one_after_the_line_and_a_past_one_is_no_plan() -> None:
    # 2026-12-02: Isaac at 19:54, "w'll start at 8:30" meant 20:30 that evening. Read at 23:00 it had
    # become Thursday 08:30 ("Meeting at 8:30" on his day). Now it is Wednesday 20:30, gone: no plan.
    isaac = PlanIn(
        chat="Isaac Kahura",
        now="2026-12-02T23:00:00+03:00",
        lines=[
            ChatLine(who="Isaac Kahura", text="w'll start at 8:30,,,,,ambia watu", at="2026-12-02T19:54:00+03:00"),
            ChatLine(who="Isaac Kahura", text="sawa,,,,piga screenshot then tuma", at="2026-12-02T21:45:00+03:00"),
        ],
    )
    assert vouch(PlanOut(has_plan=True, title="Meeting", clock="08:30", confidence=0.8), isaac) is None
    # Read while it was still ahead, it is the same evening's 20:30.
    early = isaac.model_copy(update={"now": "2026-12-02T20:00:00+03:00", "lines": isaac.lines[:1]})
    plan = vouch(PlanOut(has_plan=True, title="Meeting", clock="08:30", confidence=0.8), early)
    assert plan is not None and plan["at"].startswith("2026-12-02T20:30")


def test_the_day_is_the_day_of_the_line_that_says_the_time() -> None:
    # "before builders jam at 8:15 p.m." on Wednesday at 19:10 is Wednesday's 20:15, not Thursday's.
    gdg = PlanIn(
        chat="GDG Core Team 26/27",
        now="2026-12-02T23:46:00+03:00",
        lines=[
            ChatLine(who="Isaac Kahura", text="join the masterclass before builders jam at 8:15 p.m.", at="2026-12-02T19:10:00+03:00"),
            ChatLine(who="Fran", text="I propose a Leads Hangout on this Note", at="2026-12-02T23:19:00+03:00"),
        ],
    )
    assert vouch(PlanOut(has_plan=True, title="Leads Hangout", clock="20:15", confidence=0.8), gdg) is None
