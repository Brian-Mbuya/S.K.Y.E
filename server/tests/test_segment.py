"""Reading a typeset paper without a model.

Each fixture is a house style seen in Brian's real papers (five units, 63
files, surveyed 2026-09-18). The segmenter must read the print exactly, and
must say honestly when the print does not add up rather than guessing.
"""

from __future__ import annotations

from types import SimpleNamespace

import pytest

from app.academics import segment
from app.academics.papers import extract_questions
from app.academics.segment import read_paper
from app.models import Course, Document, DocumentPage

# The real COSC 473 paper (23/03/2021), trimmed to its structure: roman items
# under 1(a) with their own marks, marks on the line after the text, sections
# with an attempt rule in the preamble, a blank furniture page.
COSC_473_PAGE_1 = """COSC 473
Page 1 of 3
CHUKA UNIVERSITY
UNIVERSITY EXAMINATIONS
COSC 473: E- COMMERCE TECHNOLOGIES
TIME: 2 HOURS
DAY/DATE:  TUESDAY 23/03/2021
INSTRUCTIONS
 Attempt question ONE (Section A) and any other TWO from SECTION B
 ONLY the first THREE Questions attempted will be marked (Question one inclusive)
SECTION A-COMPULSORY
QUESTION ONE (30 MARKS)
a) Define the following terms.
i.
E commerce
        (2 marks)
ii.
E business
        (2 marks)
iii.
M – business
        (2 marks)
b) The portals can be differentiated on the basis of their content and intended users. Explain
the two categories of Web Portals.
        (4 marks)
c) Discuss three types of web hosting.
        (6 marks)
d) Explain critical factors responsible for success of M-commerce.       (6 marks)
e) Explain  four Security threats to e-commerce
          (8 marks)
"""
COSC_473_PAGE_2 = """COSC 473
Page 2 of 3
SECTION B
QUESTION TWO (20 MARKS)
a) Using examples differentiate between push promotional strategy and pull
promotional strategy
       (6 marks)
b) Discuss four types of revenue model For a publisher or other media site owner that are
possible online.
      (8 marks)
c) Discuss tools to secure channel communication in an ecommerce environment.
        (6 marks)
QUESTION THREE (20 MARKS)
(a) Explain the concept of a digital wallet in ecommerce.
        (2 marks)
(b) Outline the four key points of vulnerability in an e-commerce environment.
        (4 marks)
(c) Explain how non-reputation applies from both the customer and the merchant in ecommerce
security.
        (6 marks)
(d) Define the term credit card fraud showing how it is a concern in e-commerce security.
        (4 marks)
 (e) Explain how credit card fraud can  be solved
        (4 marks)
QUESTION FOUR (20 MARKS)
a) Discuss the benefits of e commerce to businesses.
       (10 marks)
b) Discuss Key features of a C2C e commerce model                                        (10 marks)
QUESTION FIVE (20 MARKS)
a) Various auction sites provide users with platforms Powered by Different types of Auction
Software .Briefly explain five basic types of online auctions:                           (10 marks)
b) With the help of examples explain the benefits of Online/Virtual Community:
                              (10 marks)
---------------------------------------------------------------------------------------------------------------------
"""
COSC_473_PAGE_3 = "COSC 473\nPage 3 of 3\n"
COSC_473 = [(1, COSC_473_PAGE_1), (2, COSC_473_PAGE_2), (3, COSC_473_PAGE_3)]


def _rows(pages):
    reading = read_paper(pages)
    assert reading is not None
    return [(q.question_number, q.subpart, q.marks, q.page_no) for q in reading.paper.questions]


# --- the real paper -----------------------------------------------------------------


def test_the_cosc_473_paper_is_read_exactly() -> None:
    reading = read_paper(COSC_473)
    assert reading is not None
    assert reading.verdict.accepted and not reading.verdict.review
    assert _rows(COSC_473) == [
        ("One", "a", 6, 1),
        ("One", "b", 4, 1),
        ("One", "c", 6, 1),
        ("One", "d", 6, 1),
        ("One", "e", 8, 1),
        ("Two", "a", 6, 2),
        ("Two", "b", 8, 2),
        ("Two", "c", 6, 2),
        ("Three", "a", 2, 2),
        ("Three", "b", 4, 2),
        ("Three", "c", 6, 2),
        ("Three", "d", 4, 2),
        ("Three", "e", 4, 2),
        ("Four", "a", 10, 2),
        ("Four", "b", 10, 2),
        ("Five", "a", 10, 2),
        ("Five", "b", 10, 2),
    ]
    paper = reading.paper
    assert paper.year == 2021
    assert [(s.name, s.questions_offered, s.questions_required) for s in paper.sections] == [
        ("A", 1, 1),
        ("B", 4, 2),
    ]
    assert [q.section for q in paper.questions][:6] == ["A"] * 5 + ["B"]


def test_roman_items_fold_into_their_subpart_and_the_text_keeps_them() -> None:
    reading = read_paper(COSC_473)
    assert reading is not None
    one_a = reading.paper.questions[0]
    assert one_a.marks == 6
    assert one_a.text == "Define the following terms. E commerce E business M – business"


def test_marks_are_stripped_from_the_text() -> None:
    reading = read_paper(COSC_473)
    assert reading is not None
    assert all("marks" not in q.text.lower() for q in reading.paper.questions)


# --- one convention per fixture -----------------------------------------------------


def test_bare_heading_totals_and_a_total_on_the_next_line() -> None:
    pages = [
        (
            1,
            "QUESTION ONE: 30 MARKS\na) First (10 marks)\nb) Second (20 marks)\n"
            "Question TWO-20 Marks\na) Only (20 marks)\n"
            "Question THREE\n[20 Marks]\n(a) Part [12 Marks]\n(b) Part [8 Marks]\n",
        )
    ]
    reading = read_paper(pages)
    assert reading is not None and not reading.verdict.review
    assert _rows(pages) == [
        ("One", "a", 10, 1),
        ("One", "b", 20, 1),
        ("Two", "a", 20, 1),
        ("Three", "a", 12, 1),
        ("Three", "b", 8, 1),
    ]


def test_a_section_total_is_the_total_of_its_only_question() -> None:
    pages = [(1, "SECTION A (30 MARKS)\nQUESTION 1\na) x (10 Marks)\nb) y (20 Marks)\n")]
    reading = read_paper(pages)
    assert reading is not None and not reading.verdict.review
    assert _rows(pages) == [("1", "a", 10, 1), ("1", "b", 20, 1)]


def test_a_rubric_line_starting_with_question_is_not_a_heading() -> None:
    pages = [
        (
            1,
            "Question number 1 is compulsory. Answer any two questions from the rest.\n"
            "SECTION A (30 MARKS)\nQUESTION 1\na) x (30 Marks)\nQuestion 2\na) y (20 Marks)\n",
        )
    ]
    reading = read_paper(pages)
    assert reading is not None
    assert [q.question_number for q in reading.paper.questions] == ["1", "2"]


def test_lettered_items_nested_in_a_subpart_add_to_it() -> None:
    """``b) … a) … (2 marks) b) … (2 marks)`` — the inner letters are items."""
    pages = [
        (
            1,
            "QUESTION ONE (10 MARKS)\na) Outline. (4 marks)\n"
            "b) Discuss the following pairs:\na) ERP and Data Mart\n(2 marks)\n"
            "b) DSS and GDSS. (2 marks)\nc) Explain. (2 marks)\n",
        )
    ]
    assert _rows(pages) == [("One", "a", 4, 1), ("One", "b", 4, 1), ("One", "c", 2, 1)]


def test_a_mark_split_across_two_lines_is_rejoined() -> None:
    pages = [(1, "QUESTION ONE (8 MARKS)\na) First (3\nmarks)\nb) Second [5\nMarks]\n")]
    assert _rows(pages) == [("One", "a", 3, 1), ("One", "b", 5, 1)]


def test_a_stem_before_the_first_subpart_is_context_not_a_row() -> None:
    pages = [
        (
            1,
            "QUESTION THREE [20 Marks]\nYou have been hired to design a web application.\n"
            "(a) List principles. [8 Marks]\n(b) Describe techniques. [12 Marks]\n",
        )
    ]
    reading = read_paper(pages)
    assert reading is not None and not reading.verdict.review
    assert _rows(pages) == [("Three", "a", 8, 1), ("Three", "b", 12, 1)]
    assert reading.paper.questions[0].text.startswith("You have been hired")


def test_a_skipped_letter_is_tolerated_but_prose_is_not_a_subpart() -> None:
    pages = [
        (
            1,
            "QUESTION FOUR (20 MARKS)\na) First (4 marks)\nb) Second (8 marks)\n"
            "c) Convert: SELECT * FROM Orders O WHERE\nO.orderdate > 2010\n(8 marks)\n"
            "e) Skipped d. (0 marks)\n",
        )
    ]
    assert _rows(pages) == [
        ("Four", "a", 4, 1),
        ("Four", "b", 8, 1),
        ("Four", "c", 8, 1),
        ("Four", "e", 0, 1),
    ]


def test_i_is_an_item_after_b_and_a_subpart_after_h() -> None:
    pages = [
        (
            1,
            "QUESTION ONE (4 MARKS)\nb) Define:\ni. x (1 mark)\nii. y (1 mark)\n"
            "c) z (1 mark)\nd) (0 marks)\ne) (0 marks)\nf) (0 marks)\ng) (0 marks)\n"
            "h) (0 marks)\ni) The ninth subpart (1 mark)\n",
        )
    ]
    rows = _rows(pages)
    assert rows[0] == ("One", "b", 2, 1)
    assert rows[-1] == ("One", "i", 1, 1)


def test_a_wrapped_answer_does_not_end_the_paper() -> None:
    pages = [
        (
            1,
            "QUESTION TWO (20 MARKS)\na) Describe the factors using examples to illustrate your\n"
            "answer\n(8 marks)\nb) More (12 marks)\nQUESTION THREE (20 MARKS)\na) Yes (20 marks)\n",
        )
    ]
    assert _rows(pages) == [("Two", "a", 8, 1), ("Two", "b", 12, 1), ("Three", "a", 20, 1)]


def test_the_marking_guide_is_not_extracted() -> None:
    pages = [
        (1, "QUESTION ONE (10 MARKS)\na) Ask (10 marks)\n"),
        (2, "MARKING GUIDE\nQUESTION ONE (10 MARKS)\na) Ask (10 marks)\nAnswer: because.\n"),
    ]
    assert _rows(pages) == [("One", "a", 10, 1)]


def test_section_rules_in_the_heading_and_in_the_preamble() -> None:
    pages = [
        (
            1,
            "INSTRUCTIONS: Answer ALL questions in section A and any other TWO in section\nB.\n"
            "SECTION A: Answer all questions in this section\nQUESTION ONE (10 MARKS)\n"
            "a) x (10 marks)\nSECTION B (Answer any TWO questions from this section)\n"
            "Question Two [5 marks]\na) y (5 marks)\nQuestion Three [5 marks]\na) z (5 marks)\n"
            "Question Four [5 marks]\na) w (5 marks)\n",
        )
    ]
    reading = read_paper(pages)
    assert reading is not None
    assert [
        (s.name, s.questions_offered, s.questions_required) for s in reading.paper.sections
    ] == [
        ("A", 1, 1),
        ("B", 3, 2),
    ]


def test_a_question_with_no_lettered_parts_is_one_row_worth_its_total() -> None:
    pages = [(1, "QUESTION FIVE (20 MARKS)\nDiscuss everything you know.\n")]
    assert _rows(pages) == [("Five", None, 20, 1)]


# --- the verdict --------------------------------------------------------------------


def test_a_paper_that_does_not_add_up_is_kept_and_flagged_not_guessed() -> None:
    pages = [
        (
            1,
            "QUESTION ONE (20 MARKS)\na) x (6 marks)\nb) y (4 marks)\nc) z (6 marks)\n"
            "d) w (6 marks)\nQUESTION TWO\na) fine (10 marks)\nb) fine (10 marks)\n"
            "QUESTION THREE (20 MARKS)\na) no mark printed\nb) y (5 marks)\nc) z (5 marks)\n"
            "d) w (10 marks)\n",
        )
    ]
    reading = read_paper(pages)
    assert reading is not None
    assert reading.verdict.accepted
    assert reading.verdict.review == {"One", "Two", "Three"}
    assert "heading says 20" in reading.verdict.summary
    assert "no total printed" in reading.verdict.summary
    assert "without a printed mark" in reading.verdict.summary


def test_a_print_that_yielded_no_marks_is_refused() -> None:
    pages = [(1, "QUESTION ONE\na) x\nb) y\nc) z\n")]
    assert read_paper(pages) is None
    verdict = segment.segment(pages).verdict()
    assert verdict.accepted is False
    assert "0 of 3 rows" in verdict.summary


def test_no_questions_means_nothing_to_read() -> None:
    assert read_paper([(1, "Lecture notes, chapter one.\n")]) is None


# --- the pipeline -------------------------------------------------------------------


async def _paper(session, text: str, *, sha: str = "0" * 64) -> Document:
    from sqlalchemy import select

    course = (await session.scalars(select(Course).where(Course.code == "COSC 473"))).first()
    if course is None:
        course = Course(user_id="brian", code="COSC 473", title="E-commerce", semester="2026.1")
        session.add(course)
        await session.flush()
    document = Document(
        user_id="brian",
        course_id=course.id,
        doc_type="past_paper",
        filename="COSC 473 Exam.pdf",
        sha256=sha,
    )
    session.add(document)
    await session.flush()
    session.add(DocumentPage(document_id=document.id, page_no=1, text=text, ocr_engine="none"))
    await session.flush()
    return document


def _brain_that_must_not_be_called():
    async def reason(*_args, **_kwargs):
        raise AssertionError("the model was asked to read a paper the print already gave")

    return SimpleNamespace(reason=reason)


async def test_extraction_reads_the_print_and_never_calls_the_model(db_session) -> None:
    document = await _paper(db_session, COSC_473_PAGE_1)
    rows = await extract_questions(
        db_session, "brian", document, brain=_brain_that_must_not_be_called()
    )
    assert [(r.question_number, r.subpart, r.marks) for r in rows] == [
        ("One", "a", 6),
        ("One", "b", 4),
        ("One", "c", 6),
        ("One", "d", 6),
        ("One", "e", 8),
    ]
    assert not any(r.needs_review for r in rows)
    assert all(r.section == "A" for r in rows)


async def test_a_question_that_does_not_add_up_is_stored_for_review(db_session) -> None:
    document = await _paper(
        db_session, "QUESTION ONE (20 MARKS)\na) x (6 marks)\nb) y (16 marks)\n"
    )
    rows = await extract_questions(
        db_session, "brian", document, brain=_brain_that_must_not_be_called()
    )
    assert [r.marks for r in rows] == [6, 16]
    assert all(r.needs_review for r in rows)


async def test_the_model_is_the_fallback_and_can_be_forced(db_session) -> None:
    calls = {"n": 0}

    async def reason(_messages, **kwargs):
        calls["n"] += 1
        return kwargs["response_model"].model_validate(
            {"questions": [{"question_number": "One", "text": "From the model.", "marks": 5}]}
        )

    brain = SimpleNamespace(reason=reason)
    # A scan whose text carries no structure: the print yields nothing.
    document = await _paper(db_session, "smudged page with no headings")
    rows = await extract_questions(db_session, "brian", document, brain=brain)
    assert calls["n"] == 1 and [r.text for r in rows] == ["From the model."]

    # A readable paper, but the caller wants the model path measured.
    readable = await _paper(db_session, COSC_473_PAGE_1, sha="1" * 64)
    rows = await extract_questions(db_session, "brian", readable, brain=brain, read_print=False)
    assert calls["n"] == 2 and [r.text for r in rows] == ["From the model."]


@pytest.mark.parametrize(
    ("raw", "expected"),
    [("ONE", "One"), ("two", "Two"), ("3", "3"), ("FOUR", "Four")],
)
def test_question_numbers_are_stored_as_printed(raw: str, expected: str) -> None:
    assert segment._printed_number(raw) == expected
