"""Jarvis talking: what Python vouches for, and what the phone gets (2026-10-10)."""

from __future__ import annotations

from app.talk import Action, Said, TalkIn, Turn, decision, render, times_backed, wants_web

NOW = "2026-10-10T21:40:00+03:00"


def test_a_reminder_is_proposed_for_his_tap_never_done() -> None:
    said = Said(
        say="Shall I remind you at 18:00, sir?",
        action=Action(kind="reminder", title="Gym", at="2026-10-11T18:00"),
    )
    d = decision(said, NOW)
    assert d["type"] == "propose"
    assert d["calls"] == [
        {"tool": "remind", "args": {"title": "Gym", "at": "2026-10-11T18:00:00+03:00"}}
    ]
    # A time he cannot read is no act at all.
    bad = decision(
        Said(say="Very good.", action=Action(kind="reminder", title="Gym", at="tomorrow")), NOW
    )
    assert bad == {"type": "respond", "text": "Very good."}
    assert (
        decision(
            Said(
                say="Noted, sir.", action=Action(kind="remember", title="I revise at the library")
            ),
            NOW,
        )["calls"][0]["tool"]
        == "remember"
    )


def test_a_time_in_the_answer_must_come_from_the_facts() -> None:
    facts = "Next: COSC 434 at 13:00 in SRP R403, leave by 12:25."
    assert times_backed("COSC 434 is at 13:00, sir; leave by 12:25.", facts)
    assert not times_backed("COSC 434 is at 14:00, sir.", facts)
    assert times_backed("Nothing until tomorrow, sir.", facts)


def test_knowledge_goes_to_the_web_his_day_does_not() -> None:
    assert wants_web("Who is the president of Kenya?")
    assert wants_web("Explain dynamic programming")
    assert not wants_web("What do I have tomorrow?")
    assert not wants_web("When is my CAT?")


def test_the_prompt_is_jarvis_with_his_facts_and_the_conversation() -> None:
    body = TalkIn(
        text="And after that?",
        briefing="Next: COSC 434 at 13:00.",
        history=[
            Turn(who="him", text="What's next?"),
            Turn(who="jarvis", text="COSC 434 at 13:00, sir."),
        ],
        now=NOW,
    )
    msgs = render(body, None)
    assert "You are Skye" in msgs[0]["content"] and "COSC 434 at 13:00." in msgs[0]["content"]
    assert [m["role"] for m in msgs][-3:] == ["user", "assistant", "user"]


def test_a_reminder_the_model_left_untimed_takes_the_time_from_his_words() -> None:
    from app.talk import when_said

    said = Said(say="I will remind you, sir.", action=Action(kind="reminder", title="Call mum”, "))
    d = decision(said, NOW, "Remind me to call mum tomorrow at 7pm")
    assert d["calls"] == [
        {"tool": "remind", "args": {"title": "call mum", "at": "2026-10-11T19:00:00+03:00"}}
    ]
    assert when_said("at 18:30", NOW) == "2026-10-11T18:30"  # 18:30 today has passed at 21:40
    assert when_said("friday 9am", NOW) == "2026-10-16T09:00"
    assert when_said("sometime", NOW) is None


def test_his_8am_backs_an_answer_saying_08_00() -> None:
    from app.talk import backed

    assert backed(
        "I'll remind you at 08:00 tomorrow, sir.",
        "Now: 22:10.",
        "Remind me to buy bread tomorrow at 8am",
    )
    assert not backed("I'll remind you at 09:00, sir.", "Now: 22:10.", "Remind me at 8am")


def test_a_greeting_is_answered_by_python_with_his_next_real_thing() -> None:
    from app.talk import greeting

    body = TalkIn(text="Good evening Jarvis, how are things?", now=NOW, next="Church, Sunday 10:00")
    assert greeting(body) == "Good evening, sir. Next: Church, Sunday 10:00."
    assert (
        greeting(TalkIn(text="hey jarvis", now="2026-10-11T08:05:00+03:00"))
        == "Good morning, sir. Nothing else on the calendar."
    )
    assert greeting(TalkIn(text="What's next?", now=NOW)) is None


def test_a_reminder_said_in_swahili_lands_at_the_right_hour() -> None:
    from app.talk import Action, Said, decision

    said = Said(
        say="I will remind you to call mum kesho saa nane.",
        action=Action(kind="reminder", title="call mum kesho saa nane"),
    )
    d = decision(said, "2026-10-11T12:30:00+03:00", "remind me to call mum kesho saa nane")
    assert d["type"] == "propose"
    assert d["calls"][0]["args"] == {"title": "call mum", "at": "2026-10-12T14:00:00+03:00"}


def test_where_a_question_was_examined_is_said_by_python() -> None:
    from app.talk import exam_note, overlap

    papers = "- COSC 434 2021: List any Four goals for component-oriented programming. [4 marks]"
    assert exam_note(papers) == "It came up in your COSC 434 2021 paper for 4 marks."
    assert (
        overlap({"component", "oriented", "programming"}, "Goals of component-oriented programming")
        == 3
    )
    assert exam_note("") == ""


def test_acronyms_count_as_words_when_finding_his_exam_questions() -> None:
    from app.talk import exam_note, words_of

    assert {"boa", "poa", "difference"} <= words_of("Explain the difference between BOA and POA")
    line = "- COSC 434 2021 · Component Based Architectures: BOA vs POA? [4 marks]"
    assert exam_note(line) == "It came up in your COSC 434 2021 paper for 4 marks."


def test_an_off_topic_page_is_no_answer_and_unknown_acronyms_are_not_guessed() -> None:
    from app.talk import TalkIn, relevant, render, unsure_terms

    q = "explain the difference between BOA and POA"
    assert not relevant("Bow and Poplar is a ward in London.", q)
    assert relevant("The Portable Object Adapter (POA) replaced the BOA in CORBA.", q)
    assert unsure_terms(q, None) == ["BOA", "POA"]
    assert unsure_terms(q, "The POA replaced the BOA.") == []
    system = render(TalkIn(text=q, now="2026-10-11T12:30:00+03:00"), None)[0]["content"]
    assert "Do not expand or define" in system
