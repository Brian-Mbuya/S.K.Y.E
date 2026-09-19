"""JarvisExtractEval: the scoring rules, the freeze, and the floor gate.

A benchmark whose scorer is wrong measures nothing, so the scorer is tested on
rows whose answer is known by construction. The gold set is frozen for the
same reason JarvisMemEval's is: a suite that can drift while extraction changes
ends up measuring whatever extraction became good at.
"""

from __future__ import annotations

from datetime import UTC, datetime

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Course, Document, PastPaperQuestion, QuestionTopic
from evals.extraction.benchmark import (
    MUST_NOT_RISE,
    ExtractedRow,
    GoldPaper,
    GoldQuestion,
    Report,
    Suite,
    is_frozen,
    key_of,
    load,
    load_manifest,
    normalise_number,
    normalise_subpart,
    score_paper,
)
from evals.extraction.runner import run, stored_rows, suggest

# --- normalisation ------------------------------------------------------------------


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("One", "1"),
        ("Question One", "1"),
        ("QUESTION THREE", "3"),
        ("Q2", "2"),
        ("q 4.", "4"),
        ("1.", "1"),
        ("7)", "7"),
        ("Twenty", "20"),
        ("1a", "1a"),  # not a word; left as printed
    ],
)
def test_question_numbers_as_words_and_digits_are_one_key(raw: str, expected: str) -> None:
    assert normalise_number(raw) == expected


@pytest.mark.parametrize(
    ("raw", "expected"),
    [("(a)", "a"), ("a.", "a"), ("A", "a"), (" b ", "b"), ("(ii)", "ii"), ("", None), (None, None)],
)
def test_subparts_ignore_brackets_dots_and_case(raw: str | None, expected: str | None) -> None:
    assert normalise_subpart(raw) == expected


def test_a_key_combines_both() -> None:
    assert key_of("Question One", "(a)") == ("1", "a")
    assert key_of("Two", None) == ("2", None)


# --- scoring ------------------------------------------------------------------------


def _gold(*rows: tuple[str, str | None, int | None]) -> GoldPaper:
    return GoldPaper(
        id="p",
        filename="p.pdf",
        approved=True,
        questions=[
            GoldQuestion(number=n, subpart=s, marks=m, page=1, topics=["T1"]) for n, s, m in rows
        ],
    )


def _row(n: str, s: str | None, m: int | None, *, page: int = 1, topics=("T1",)) -> ExtractedRow:
    return ExtractedRow(number=n, subpart=s, marks=m, page=page, topics=list(topics))


def test_a_perfect_extraction_scores_one_everywhere() -> None:
    paper = _gold(("One", "a", 4), ("One", "b", 6), ("Two", None, 20))
    rows = [_row("1", "(a)", 4), _row("1", "(b)", 6), _row("2", None, 20)]
    metrics = Report([score_paper(paper, rows)]).metrics()
    assert metrics["segmentation_precision"] == 1.0
    assert metrics["segmentation_recall"] == 1.0
    assert metrics["segmentation_f1"] == 1.0
    assert metrics["marks_accuracy"] == 1.0
    assert metrics["marks_missing_rate"] == 0.0
    assert metrics["page_accuracy"] == 1.0
    assert metrics["primary_topic_accuracy"] == 1.0
    assert metrics["topic_f1"] == 1.0


def test_an_invented_subpart_costs_precision_not_recall() -> None:
    paper = _gold(("One", "a", 4), ("One", "b", 6))
    rows = [_row("1", "a", 4), _row("1", "b", 6), _row("1", "c", 2)]
    score = score_paper(paper, rows)
    assert (score.true_positive, score.false_positive, score.false_negative) == (2, 1, 0)
    assert score.precision == pytest.approx(2 / 3)
    assert score.recall == 1.0
    assert score.invented == ["1c"]


def test_a_merged_subpart_costs_recall_not_precision() -> None:
    paper = _gold(("One", "a", 4), ("One", "b", 6))
    rows = [_row("1", None, 10)]  # the two parts folded into one
    score = score_paper(paper, rows)
    assert (score.true_positive, score.false_positive, score.false_negative) == (0, 1, 2)
    assert score.missed == ["1a", "1b"]
    assert score.f1 == 0.0


def test_a_duplicate_row_for_one_key_is_an_invention() -> None:
    paper = _gold(("One", "a", 4))
    score = score_paper(paper, [_row("1", "a", 4), _row("One", "(a)", 4)])
    assert (score.true_positive, score.false_positive) == (1, 1)


def test_a_missing_printed_mark_is_counted_as_missing_not_zero() -> None:
    paper = _gold(("One", "a", 4), ("One", "b", 6))
    rows = [_row("1", "a", None), _row("1", "b", 6)]
    metrics = Report([score_paper(paper, rows)]).metrics()
    assert metrics["marks_accuracy"] == 0.5
    assert metrics["marks_missing_rate"] == 0.5


def test_a_row_the_labeller_left_unmarked_measures_nothing() -> None:
    paper = _gold(("One", "a", None))
    metrics = Report([score_paper(paper, [_row("1", "a", 7)])]).metrics()
    assert metrics["marks_accuracy"] is None
    assert metrics["marks_missing_rate"] is None


def test_page_and_topic_are_scored_only_on_matched_rows() -> None:
    paper = _gold(("One", "a", 4), ("One", "b", 6))
    rows = [_row("1", "a", 4, page=2, topics=("T9", "T1"))]  # found one, wrong page, wrong primary
    metrics = Report([score_paper(paper, rows)]).metrics()
    assert metrics["page_accuracy"] == 0.0
    assert metrics["primary_topic_accuracy"] == 0.0
    # The gold set {T1} vs predicted {T9, T1}: precision 0.5, recall 1.
    assert metrics["topic_f1"] == pytest.approx(2 * 0.5 * 1 / 1.5)


def test_rows_without_gold_topics_do_not_dilute_topic_scores() -> None:
    paper = GoldPaper(
        id="p",
        filename="p.pdf",
        approved=True,
        questions=[
            GoldQuestion(number="1", subpart="a", topics=["T1"]),
            GoldQuestion(number="1", subpart="b", topics=[]),
        ],
    )
    rows = [_row("1", "a", None, topics=("T1",)), _row("1", "b", None, topics=("T7",))]
    metrics = Report([score_paper(paper, rows)]).metrics()
    assert metrics["primary_topic_accuracy"] == 1.0
    assert metrics["topic_f1"] == 1.0


def test_metrics_pool_across_papers_rather_than_averaging_papers() -> None:
    """Two rows right out of ten is 20%, not the mean of 100% and 0%."""
    big = score_paper(_gold(*[("One", chr(97 + i), 2) for i in range(9)]), [])
    small = score_paper(_gold(("Two", None, 20)), [_row("2", None, 20)])
    metrics = Report([big, small]).metrics()
    assert metrics["segmentation_recall"] == pytest.approx(0.1)


def test_an_empty_report_reports_nothing_as_none() -> None:
    assert all(value is None for value in Report().metrics().values())


# --- the suite --------------------------------------------------------------------


def test_duplicate_rows_and_ids_are_caught() -> None:
    paper = GoldPaper(
        id="p",
        filename="p.pdf",
        approved=True,
        questions=[
            GoldQuestion(number="One", subpart="(a)"),
            GoldQuestion(number="1", subpart="a"),
        ],
    )
    problems = Suite(papers=[paper, paper]).check()
    assert any("duplicate row 1a" in p for p in problems)
    assert any("duplicate paper id" in p for p in problems)


def test_an_approved_paper_with_no_rows_is_not_scoreable() -> None:
    assert GoldPaper(id="p", filename="p.pdf", approved=True).check()


def test_drafts_are_never_scored() -> None:
    suite = Suite(
        papers=[
            GoldPaper(
                id="yes", filename="a.pdf", approved=True, questions=[GoldQuestion(number="1")]
            ),
            GoldPaper(
                id="no", filename="b.pdf", source="suggested", questions=[GoldQuestion(number="1")]
            ),
        ]
    )
    assert [p.id for p in suite.approved] == ["yes"]
    assert [p.id for p in suite.pending] == ["no"]


# --- the freeze and the floor ---------------------------------------------------


def test_the_gold_set_still_matches_the_manifest_it_was_frozen_at() -> None:
    frozen, actual = is_frozen()
    assert frozen, (
        f"gold.json has changed (now {actual[:16]}…). Re-freeze deliberately with "
        "`python -m evals.extraction run --freeze` and review the diff."
    )


def test_the_shipped_gold_set_is_scoreable() -> None:
    assert load().check() == []


def test_the_manifest_never_reads_an_unmeasured_metric_as_perfect() -> None:
    manifest = load_manifest()
    floor = manifest.get("floor")
    if floor is None:
        assert manifest["paper_count"] == 0  # nothing approved yet: no floor to hold
        return
    assert manifest["paper_count"] == len(load().approved)
    for name in MUST_NOT_RISE:
        assert name in floor


# --- the runner, against the real read path ----------------------------------------


async def _paper_in_db(session: AsyncSession) -> Document:
    course = Course(user_id="brian", code="COSC 473", title="E-commerce", semester="2026.1")
    session.add(course)
    await session.flush()
    document = Document(
        user_id="brian",
        course_id=course.id,
        doc_type="past_paper",
        filename="COSC 473 Exam.pdf",
        sha256="0" * 64,
        ocr_status="done",
    )
    session.add(document)
    await session.flush()
    rows = [
        PastPaperQuestion(
            user_id="brian",
            document_id=document.id,
            course_id=course.id,
            question_number="One",
            subpart="a",
            text="Define e-commerce.",
            marks=4,
            page_no=1,
        ),
        PastPaperQuestion(
            user_id="brian",
            document_id=document.id,
            course_id=course.id,
            question_number="One",
            subpart="b",
            text="Explain B2B.",
            marks=None,
            page_no=1,
        ),
        PastPaperQuestion(
            user_id="brian",
            document_id=document.id,
            course_id=course.id,
            question_number="One",
            subpart="c",
            text="A retired row.",
            marks=6,
            page_no=1,
            deleted_at=datetime.now(UTC),
        ),
    ]
    session.add_all(rows)
    await session.flush()
    session.add_all(
        [
            QuestionTopic(
                user_id="brian", question_id=rows[0].id, topic_id="T-low", confidence=0.2
            ),
            QuestionTopic(
                user_id="brian", question_id=rows[0].id, topic_id="T-high", confidence=0.9
            ),
        ]
    )
    await session.commit()
    return document


async def test_stored_rows_read_live_rows_with_topics_most_confident_first(db_session) -> None:
    document = await _paper_in_db(db_session)
    rows = await stored_rows(db_session, document)
    assert [(r.number, r.subpart, r.marks) for r in rows] == [("One", "a", 4), ("One", "b", None)]
    assert rows[0].topics == ["T-high", "T-low"]
    assert rows[1].topics == []


async def test_run_scores_only_papers_it_can_find_and_says_why_not(db_session) -> None:
    await _paper_in_db(db_session)
    suite = Suite(
        papers=[
            GoldPaper(
                id="cosc-473",
                filename="COSC 473 Exam.pdf",
                approved=True,
                questions=[
                    GoldQuestion(number="1", subpart="a", marks=4, page=1, topics=["T-high"]),
                    GoldQuestion(number="1", subpart="b", marks=6, page=1),
                    GoldQuestion(number="1", subpart="c", marks=6, page=2),
                ],
            ),
            GoldPaper(
                id="ghost",
                filename="never-uploaded.pdf",
                approved=True,
                questions=[GoldQuestion(number="1")],
            ),
        ]
    )
    log = await run(db_session, suite, user_id="brian")
    metrics = log.report.metrics()
    assert log.skipped == {"ghost": "no document named 'never-uploaded.pdf'"}
    assert metrics["segmentation_recall"] == pytest.approx(2 / 3)  # 1c was retired
    assert metrics["segmentation_precision"] == 1.0
    assert metrics["marks_missing_rate"] == 0.5  # 1b printed 6, stored None
    assert metrics["primary_topic_accuracy"] == 1.0


async def test_suggest_drafts_the_systems_rows_as_unapproved(db_session) -> None:
    await _paper_in_db(db_session)
    draft = await suggest(db_session, "brian", "COSC 473 Exam.pdf")
    assert draft is not None
    assert draft.approved is False
    assert draft.source == "suggested"
    assert draft.id == "cosc-473-exam"
    assert draft.unit == "COSC 473"
    assert [(q.number, q.subpart, q.marks, q.topics) for q in draft.questions] == [
        ("One", "a", 4, ["T-high", "T-low"]),
        ("One", "b", None, []),
    ]
    assert await suggest(db_session, "brian", "missing.pdf") is None


async def test_suggest_can_run_the_live_pipeline_first(db_session) -> None:
    """A paper nobody has extracted yet can still be drafted — the past-paper
    pipeline has no production caller, so the eval has to be able to run it."""
    import json
    from types import SimpleNamespace

    from app.models import DocumentPage

    document = await _paper_in_db(db_session)
    db_session.add(
        DocumentPage(document_id=document.id, page_no=1, text="Question Two", ocr_engine="none")
    )
    await db_session.commit()

    payload = {
        "questions": [
            {
                "question_number": "Two",
                "subpart": None,
                "text": "Discuss.",
                "marks": 20,
                "page_no": 1,
            }
        ]
    }

    async def reason(messages, **kwargs):
        return kwargs["response_model"].model_validate(json.loads(json.dumps(payload)))

    draft = await suggest(
        db_session, "brian", "COSC 473 Exam.pdf", brain=SimpleNamespace(reason=reason)
    )
    assert draft is not None
    # Re-extraction retired the earlier rows the model did not produce again;
    # the unit has no approved taxonomy, so no topics were classified.
    assert [(q.number, q.subpart, q.marks) for q in draft.questions] == [("Two", None, 20)]
    assert draft.questions[0].topics == []
