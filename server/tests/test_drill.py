"""Revision drills (2026-10-11): asked from his past papers, marked against his notes."""

from __future__ import annotations

import random

from app.models import Question
from app.retrieval.corpus import Passage
from app.study.drill import Marking, passed, pick, render, vouched


def _q(
    qid: str, marks: int | None = 4, text: str = "Explain the three-way handshake in TCP."
) -> Question:
    return Question(id=qid, user_id="brian", text=text, marks=marks)


def _p() -> Passage:
    return Passage(
        chunk_id="c1",
        document_id="d1",
        document_title="COSC 434 notes",
        page_no=3,
        heading=None,
        text="SYN, SYN-ACK, ACK.",
        course_code="COSC 434",
        score=1.0,
    )


def test_due_first_then_wrong_then_untried() -> None:
    pool = [_q("a"), _q("b"), _q("c"), _q("d")]
    rng = random.Random(1)
    assert pick(pool, due={"c"}, wrong={"b"}, tried={"a", "b"}, avoid=set(), rng=rng) == (
        pool[2],
        "due for review",
    )
    assert pick(pool, due=set(), wrong={"b"}, tried={"a", "b"}, avoid=set(), rng=rng) == (
        pool[1],
        "you missed it last time",
    )
    q, why = pick(pool, due=set(), wrong=set(), tried={"a", "b"}, avoid=set(), rng=rng) or (
        None,
        "",
    )
    assert why == "not tried yet" and q is not None and q.id in {"c", "d"}


def test_asked_this_sitting_is_not_asked_again_and_short_ones_come_first() -> None:
    pool = [_q("long", marks=20), _q("short", marks=4), _q("blank", text="  ")]
    for seed in range(5):
        chosen = pick(pool, set(), set(), set(), avoid=set(), rng=random.Random(seed))
        assert chosen is not None and chosen[0].id == "short"
    chosen = pick(pool, set(), set(), set(), avoid={"short"}, rng=random.Random(0))
    assert chosen is not None and chosen[0].id == "long"
    assert pick(pool, set(), set(), set(), avoid={"short", "long"}, rng=random.Random(0)) is None


def test_python_vouches_for_the_score_and_the_notes() -> None:
    m = Marking(
        score=9,
        got=["SYN", ""],
        missed=["ACK"],
        model_answer="SYN, SYN-ACK, ACK",
        from_notes=True,
        say="Three of four, sir.",
    )
    v = vouched(m, 4, [])
    assert v.score == 4
    # No passage was given, so it cannot be "from your notes".
    assert v.from_notes is False
    assert v.got == ["SYN"]
    assert vouched(m, 4, [_p()]).from_notes is True


def test_half_marks_pass() -> None:
    assert passed(2, 4) and passed(3, 5) and not passed(2, 5) and not passed(0, 1)


def test_the_examiner_sees_the_question_his_notes_and_his_answer() -> None:
    msgs = render("Explain TCP's handshake.", 4, "syn then ack", [_p()])
    assert msgs[0]["role"] == "system" and "examiner" in msgs[0]["content"]
    assert (
        "(4 marks)" in msgs[1]["content"]
        and "SYN, SYN-ACK, ACK." in msgs[1]["content"]
        and "syn then ack" in msgs[1]["content"]
    )
    assert "(no answer)" in render("Q", 2, "  ", [])[1]["content"]


def test_after_marking_jarvis_says_two_sentences_at_most() -> None:
    from app.study.drill import short

    said = "Sir, you scored 2 out of 4. You missed modularity. The model answer lists four. Focus."
    assert short(said) == "Sir, you scored 2 out of 4. You missed modularity."
    assert short("Full marks, sir.") == "Full marks, sir."


def test_past_papers_are_context_not_notes() -> None:
    msgs = render("Explain TCP's handshake.", 4, "syn", [], [_p()])
    assert "(none of his notes cover this)" in msgs[1]["content"]
    assert "Related questions from his past papers" in msgs[1]["content"]


def test_a_card_jarvis_is_not_sure_of_is_no_card() -> None:
    from app.study.drill import Back, back_of, wrist_sized

    assert back_of(
        Back(points=["Reusability", " maintainability. ", "", "modularity"], sure=True)
    ) == ("Reusability; maintainability; modularity")
    assert back_of(Back(points=["Before Onsite Activity"], sure=False)) is None
    assert back_of(Back(points=[], sure=True)) is None
    assert wrist_sized(_q("a", marks=4))
    assert not wrist_sized(_q("b", marks=10))
    assert not wrist_sized(_q("c", marks=4, text="x " * 120))


def test_a_card_keeps_whole_points_and_the_examiner_gets_the_reference() -> None:
    from app.study.drill import Back, back_of

    long = Back(
        points=[
            "Constructor of the bean class",
            "Static factory method",
            "Instance factory method",
        ],
        sure=True,
    )
    assert back_of(long, limit=60) == "Constructor of the bean class; Static factory method"
    msgs = render("What is CORBA?", 2, "a standard", [], None, "CORBA is a standard by the OMG.")
    assert "Reference (from the web):\nCORBA is a standard by the OMG." in msgs[1]["content"]
