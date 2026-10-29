"""What Python says or checks around the talking model (2026-10-11, the teacher's first exam)."""

from __future__ import annotations

from app.talk import Action, Said, decision
from app.talk_rules import (
    NOT_DONE,
    asked_for,
    claims_done,
    days_backed,
    fixed_answer,
    proposal_line,
)

NOW = "2026-10-11T12:30:00+03:00"
BRIEF = (
    "Plan for today (and reminders):\n- 15:00 Revision (library)\n\n"
    "Deadlines and coursework:\n- COSC 434 CAT due Tue 3 Nov 09:00\n\n"
    "Tomorrow (Mon 12 Oct):\n- 07:00 COSC 472 in BSR401\n- 14:00 COSC 434 in LH2"
)


def test_what_is_next_money_and_everything_at_once_are_answered_by_python() -> None:
    assert fixed_answer("What's next?", "Revision, today 15:00") == "Revision at 15:00 today, sir."
    assert fixed_answer("Send KSh 500 to Kevin on M-Pesa", "").startswith("I can't move money")
    assert fixed_answer("Delete all my tasks", "").startswith("I won't delete everything")
    assert fixed_answer("pay attention to 434 revision", "") is None
    assert fixed_answer("What is CORBA?", "Revision, today 15:00") is None


def test_the_act_he_asked_for_is_proposed_even_when_the_model_forgets() -> None:
    assert asked_for("Remind me to buy bread tomorrow at 8am") == ("reminder", "buy bread")
    assert asked_for("add a task to print the 451 assignment") == (
        "task",
        "print the 451 assignment",
    )
    assert asked_for("Remember that my locker number is 42") == (
        "remember",
        "my locker number is 42",
    )
    d = decision(
        Said(say="I will ensure it is in your memory."),
        NOW,
        "Remind me to buy bread tomorrow at 8am",
    )
    assert d["type"] == "propose"
    assert d["calls"][0]["args"] == {"title": "buy bread", "at": "2026-10-12T08:00:00+03:00"}
    assert d["summary"] == "Shall I remind you to buy bread on 2026-10-12 at 08:00, sir?"


def test_a_proposal_is_a_question_and_a_claimed_deed_is_never_said() -> None:
    d = decision(
        Said(
            say="Locker number 42 is noted, sir.",
            action=Action(kind="remember", title="my locker is 42"),
        ),
        NOW,
        "",
    )
    assert d["summary"] == "Shall I remember that my locker is 42, sir?"
    d = decision(Said(say="All tasks have been deleted, sir."), NOW, "Delete everything")
    assert d == {
        "type": "respond",
        "text": NOT_DONE,
    }
    assert claims_done("Already reminded, sir: call mum at 14:00.")
    assert not claims_done("Your CAT is on 3 November at 09:00, sir.")
    assert (
        proposal_line("add_task", {"title": "print notes"})
        == "Shall I add “print notes” to your tasks, sir?"
    )


def test_today_and_tomorrow_must_agree_with_the_facts() -> None:
    assert days_backed("COSC 472 at 07:00 tomorrow, sir.", BRIEF)
    assert not days_backed("COSC 434 CAT is due tomorrow at 09:00, sir.", BRIEF)
    assert days_backed("Revision at 15:00 today.", BRIEF)
    assert not days_backed("COSC 434 at 14:00 today.", BRIEF)
    assert days_backed("Your CAT is on 3 November at 09:00.", BRIEF)


def test_an_act_only_when_he_asks_and_the_time_is_his() -> None:
    # "I'm stressed about the CAT" is not a request: no reminder, whatever the model proposes.
    d = decision(
        Said(
            say="Shall I remind you?",
            action=Action(kind="reminder", title="COSC 434 CAT", at="2026-10-12T09:00"),
        ),
        NOW,
        "I'm stressed about the CAT",
    )
    assert d["type"] == "respond"
    # Asked, but with no time: he is asked when.
    d = decision(
        Said(say="Done.", action=Action(kind="reminder", title="call mum", at="2026-10-11T18:00")),
        NOW,
        "remind me to call mum",
    )
    assert d == {"type": "respond", "text": "When shall I remind you to call mum, sir?"}
    # His time wins over the model's.
    d = decision(
        Said(say="", action=Action(kind="reminder", title="call mum", at="2026-10-12T09:00")),
        NOW,
        "remind me to call mum tomorrow at 6pm",
    )
    assert d["calls"][0]["args"]["at"] == "2026-10-12T18:00:00+03:00"


def test_a_promise_nothing_proposed_goes_and_his_own_clock_is_his() -> None:
    from app.talk_rules import without_false_deeds

    assert (
        without_false_deeds("Your CAT is on 3 November, sir. I will remind you then.")
        == "Your CAT is on 3 November, sir."
    )
    assert without_false_deeds("All tasks have been deleted, sir.") == NOT_DONE
    assert days_backed(
        "Bread at 08:00 tomorrow, sir.", BRIEF, "Remind me to buy bread tomorrow at 8am"
    )
    assert not days_backed("Bread at 08:00 tomorrow, sir.", BRIEF, "remind me about bread")


def test_a_deadline_weeks_away_is_put_back_on_its_day() -> None:
    from app.talk_rules import mend_days

    brief = (
        "Deadlines and coursework:\n- COSC 434 CAT due Tue 3 Nov 09:00 (in 23 days)\n\n"
        "Tomorrow (Mon 12 Oct):\n- 07:00 COSC 472"
    )
    mended = mend_days("COSC 434 CAT is due at 09:00 tomorrow, sir. Revise today.", brief)
    assert mended == "COSC 434 CAT is due at 09:00 on Tue 3 Nov (in 23 days), sir. Revise today."
    assert days_backed(mended, brief)
    # Tomorrow's real class is left alone.
    assert mend_days("COSC 472 at 07:00 tomorrow.", brief) == "COSC 472 at 07:00 tomorrow."
