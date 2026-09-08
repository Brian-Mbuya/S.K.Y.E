"""Past-paper intelligence.

The rules being defended: the model may only map onto approved topic ids,
analytics read only what a human verified, marks are weighted rather than
counted, and two scans of one sitting are one paper.
"""

from __future__ import annotations

import json
from types import SimpleNamespace

import pytest
from sqlalchemy import select

from app.academics.papers import (
    TaxonomyNotApproved,
    approve_taxonomy,
    classify_questions,
    extract_questions,
    extraction_confidence,
    papers_analysed,
    review_queue,
    topic_signals,
)
from app.models import (
    Course,
    Document,
    DocumentPage,
    PaperSection,
    PastPaperQuestion,
    QuestionTopic,
    TopicTaxonomy,
    UnitTopic,
)

USER = "brian"


def _brain(payload: dict):
    async def reason(messages, **kwargs):
        return kwargs["response_model"].model_validate(json.loads(json.dumps(payload)))

    return SimpleNamespace(reason=reason)


async def _course(session) -> Course:
    course = Course(
        user_id=USER,
        code="COSC 434",
        title="Component Based Architectures",
        semester="SEM1-26/27",
    )
    session.add(course)
    await session.flush()
    return course


async def _paper(session, course, filename="COSC 434.pdf", pages=(("Question One",),)) -> Document:
    document = Document(
        user_id=USER,
        filename=filename,
        sha256=filename,
        doc_type="past_paper",
        course_id=course.id,
    )
    session.add(document)
    await session.flush()
    for page_no, text in enumerate(pages, start=1):
        session.add(
            DocumentPage(
                document_id=document.id,
                page_no=page_no,
                text=text if isinstance(text, str) else text[0],
                ocr_engine="none",
            )
        )
    await session.flush()
    return document


async def _taxonomy(session, course, names: list[str], *, status="approved") -> list[UnitTopic]:
    taxonomy = TopicTaxonomy(
        user_id=USER, course_id=course.id, status=status, derived_from="manual"
    )
    session.add(taxonomy)
    await session.flush()
    topics = []
    for ordinal, name in enumerate(names):
        topic = UnitTopic(
            user_id=USER,
            taxonomy_id=taxonomy.id,
            course_id=course.id,
            name=name,
            ordinal=ordinal,
        )
        session.add(topic)
        topics.append(topic)
    await session.flush()
    return topics


# --- extraction -------------------------------------------------------------


async def test_subparts_become_their_own_rows(db_session) -> None:
    course = await _course(db_session)
    document = await _paper(db_session, course, pages=("Question Three ...",))

    rows = await extract_questions(
        db_session,
        USER,
        document,
        brain=_brain(
            {
                "year": 2021,
                "exam_type": "final",
                "questions": [
                    {
                        "question_number": "Three",
                        "subpart": "a",
                        "text": "Describe CCM CORBA communications.",
                        "marks": 6,
                        "page_no": 2,
                    },
                    {
                        "question_number": "Three",
                        "subpart": "b",
                        "text": "What is the difference between BOA and POA?",
                        "marks": 4,
                        "page_no": 2,
                    },
                ],
            }
        ),
    )
    assert len(rows) == 2
    assert {r.subpart for r in rows} == {"a", "b"}
    assert all(r.question_number == "Three" for r in rows)
    assert all(r.year == 2021 for r in rows)
    # Nothing is trusted yet.
    assert all(not r.verified_by_user for r in rows)


async def test_re_extracting_updates_rather_than_doubling(db_session) -> None:
    """Two copies of a question would double its marks in every signal."""
    course = await _course(db_session)
    document = await _paper(db_session, course, pages=("Question One ...",))
    payload = {
        "year": 2021,
        "questions": [
            {"question_number": "One", "subpart": "a", "text": "First.", "marks": 6, "page_no": 1}
        ],
    }
    await extract_questions(db_session, USER, document, brain=_brain(payload))
    payload["questions"][0]["text"] = "First, corrected."
    await extract_questions(db_session, USER, document, brain=_brain(payload))

    rows = list((await db_session.scalars(select(PastPaperQuestion))).all())
    assert len(rows) == 1
    assert rows[0].text == "First, corrected."


async def test_a_question_with_no_marks_is_flagged_not_counted_as_zero(db_session) -> None:
    course = await _course(db_session)
    document = await _paper(db_session, course, pages=("Question One ...",))
    rows = await extract_questions(
        db_session,
        USER,
        document,
        brain=_brain(
            {"questions": [{"question_number": "One", "subpart": None, "text": "No marks shown."}]}
        ),
    )
    assert rows[0].needs_review is True


# --- the taxonomy gate ------------------------------------------------------


async def test_classification_refuses_without_an_approved_taxonomy(db_session) -> None:
    """Classifying against a provisional list produces signals that change
    meaning the moment the list is edited."""
    course = await _course(db_session)
    await _taxonomy(db_session, course, ["CORBA"], status="draft")
    document = await _paper(db_session, course)
    question = PastPaperQuestion(
        user_id=USER,
        document_id=document.id,
        course_id=course.id,
        question_number="One",
        text="Describe CORBA.",
        marks=6,
    )
    db_session.add(question)
    await db_session.flush()

    with pytest.raises(TaxonomyNotApproved):
        await classify_questions(
            db_session, USER, course.id, [question], brain=_brain({"results": []})
        )


async def test_a_topic_the_model_invented_is_dropped(db_session) -> None:
    """The one thing the prompt forbids. It must not reach the database, or it
    will report itself as important forever."""
    course = await _course(db_session)
    topics = await _taxonomy(db_session, course, ["CORBA and CCM"])
    document = await _paper(db_session, course)
    question = PastPaperQuestion(
        user_id=USER,
        document_id=document.id,
        course_id=course.id,
        question_number="One",
        text="Describe CORBA.",
        marks=6,
    )
    db_session.add(question)
    await db_session.flush()

    applied = await classify_questions(
        db_session,
        USER,
        course.id,
        [question],
        brain=_brain(
            {
                "results": [
                    {
                        "question_id": question.id,
                        "topics": [
                            {"topic_id": topics[0].id, "confidence": 0.9},
                            {"topic_id": "a-topic-i-made-up", "confidence": 0.95},
                        ],
                    }
                ]
            }
        ),
    )
    assert applied == 1
    stored = list((await db_session.scalars(select(QuestionTopic))).all())
    assert len(stored) == 1
    assert stored[0].topic_id == topics[0].id


async def test_a_human_ruling_is_not_overwritten_by_the_model(db_session) -> None:
    course = await _course(db_session)
    topics = await _taxonomy(db_session, course, ["CORBA and CCM"])
    document = await _paper(db_session, course)
    question = PastPaperQuestion(
        user_id=USER,
        document_id=document.id,
        course_id=course.id,
        question_number="One",
        text="Describe CORBA.",
        marks=6,
    )
    db_session.add(question)
    await db_session.flush()
    db_session.add(
        QuestionTopic(
            user_id=USER,
            question_id=question.id,
            topic_id=topics[0].id,
            confidence=1.0,
            source="user",
            verified_by_user=True,
        )
    )
    await db_session.flush()

    await classify_questions(
        db_session,
        USER,
        course.id,
        [question],
        brain=_brain(
            {
                "results": [
                    {
                        "question_id": question.id,
                        "topics": [{"topic_id": topics[0].id, "confidence": 0.2}],
                    }
                ]
            }
        ),
    )
    mapping = (await db_session.scalars(select(QuestionTopic))).one()
    assert mapping.confidence == 1.0
    assert mapping.source == "user"


async def test_approving_a_taxonomy_retires_the_previous_one(db_session) -> None:
    course = await _course(db_session)
    await _taxonomy(db_session, course, ["Old"])
    second = TopicTaxonomy(user_id=USER, course_id=course.id, status="draft", version=2)
    db_session.add(second)
    await db_session.flush()

    await approve_taxonomy(db_session, USER, second.id)
    rows = {t.version: t.status for t in (await db_session.scalars(select(TopicTaxonomy))).all()}
    assert rows[2] == "approved"
    assert rows[1] == "superseded"


# --- signals ----------------------------------------------------------------


async def _classified(db_session, course, *, verified: bool, marks=(6, 20)):
    topics = await _taxonomy(db_session, course, ["CORBA and CCM", "OSGi"])
    document = await _paper(db_session, course)
    for index, mark in enumerate(marks):
        question = PastPaperQuestion(
            user_id=USER,
            document_id=document.id,
            course_id=course.id,
            question_number=str(index),
            text=f"Question {index}",
            marks=mark,
            verified_by_user=verified,
        )
        db_session.add(question)
        await db_session.flush()
        db_session.add(
            QuestionTopic(
                user_id=USER,
                question_id=question.id,
                topic_id=topics[index % 2].id,
                confidence=1.0,
                verified_by_user=verified,
            )
        )
    await db_session.flush()
    return topics, document


async def test_signals_weight_by_marks_not_by_count(db_session) -> None:
    """A four-mark definition and a twenty-mark design question are not equal
    evidence, however often each is mentioned."""
    course = await _course(db_session)
    await _classified(db_session, course, verified=True, marks=(6, 20))

    signals = await topic_signals(db_session, USER, course.id)
    assert [s.topic for s in signals] == ["OSGi", "CORBA and CCM"]
    assert signals[0].mark_weight == 20.0
    assert signals[1].mark_weight == 6.0


async def test_unverified_extraction_never_becomes_a_statistic(db_session) -> None:
    """The data-integrity rule, enforced in the query layer rather than by
    convention: a suggestion is not evidence."""
    course = await _course(db_session)
    await _classified(db_session, course, verified=False)

    assert await topic_signals(db_session, USER, course.id) == []
    assert await papers_analysed(db_session, USER, course.id) == 0


async def test_two_scans_of_one_sitting_count_as_one_paper(db_session) -> None:
    """Counting them separately halves every per-paper number while looking
    like more evidence."""
    course = await _course(db_session)
    first = await _paper(db_session, course, filename="COSC 434 (2).pdf")
    second = await _paper(db_session, course, filename="COSC 434 (3).pdf")
    first.duplicate_group_id = "grp"
    second.duplicate_group_id = "grp"
    for document in (first, second):
        db_session.add(
            PastPaperQuestion(
                user_id=USER,
                document_id=document.id,
                course_id=course.id,
                question_number="One",
                text="Same question, scanned twice.",
                marks=6,
                verified_by_user=True,
            )
        )
    await db_session.flush()

    assert await papers_analysed(db_session, USER, course.id) == 1


# --- the correction surface -------------------------------------------------


async def test_confidence_dashboard_reports_what_is_unverified(db_session) -> None:
    course = await _course(db_session)
    await _classified(db_session, course, verified=False)

    confidence = await extraction_confidence(db_session, USER, course.id)
    assert confidence.questions == 2
    assert confidence.verified_questions == 0
    assert confidence.marks_captured == 26
    assert confidence.needs_attention >= 2


async def test_the_review_queue_shows_the_least_certain_first(db_session) -> None:
    course = await _course(db_session)
    topics = await _taxonomy(db_session, course, ["CORBA and CCM", "OSGi"])
    document = await _paper(db_session, course)
    for confidence, topic in ((0.9, topics[0]), (0.2, topics[1])):
        question = PastPaperQuestion(
            user_id=USER,
            document_id=document.id,
            course_id=course.id,
            question_number=str(confidence),
            text="q",
            marks=4,
        )
        db_session.add(question)
        await db_session.flush()
        db_session.add(
            QuestionTopic(
                user_id=USER,
                question_id=question.id,
                topic_id=topic.id,
                confidence=confidence,
            )
        )
    await db_session.flush()

    queue = await review_queue(db_session, USER, course.id)
    assert [round(m.confidence, 1) for m, _q, _t in queue] == [0.2, 0.9]


# --- guarding against malformed extraction ----------------------------------


def test_a_garbled_section_label_is_discarded() -> None:
    """One live run produced "B,subpart: d". A malformed label breaks the
    attempt-weight lookup silently, which is worse than having none."""
    from app.academics.papers import clean_section

    assert clean_section("A") == "A"
    assert clean_section("Section B") == "Section B"
    assert clean_section(" B ") == "B"
    assert clean_section("B,subpart: d") is None
    assert clean_section("") is None
    assert clean_section(None) is None


async def test_the_same_question_extracted_twice_is_stored_once(db_session) -> None:
    """The marking guide repeats every question. Counting the repeat would
    double that question's marks in every signal derived from it."""
    course = await _course(db_session)
    document = await _paper(db_session, course, pages=("Question Seven ...",))

    rows = await extract_questions(
        db_session,
        USER,
        document,
        brain=_brain(
            {
                "questions": [
                    {
                        "question_number": "Seven",
                        "subpart": "d",
                        "text": "State four bundle lifecycle states.",
                        "marks": 4,
                    },
                    {
                        "question_number": "Seven",
                        "subpart": None,
                        "text": "State  four   bundle lifecycle states.",
                        "marks": 4,
                    },
                ]
            }
        ),
    )
    assert len(rows) == 1
    assert rows[0].subpart == "d"
    assert sum(r.marks or 0 for r in rows) == 4


async def test_section_rules_are_stored_and_bounded(db_session) -> None:
    course = await _course(db_session)
    document = await _paper(db_session, course, pages=("Section A ...",))

    await extract_questions(
        db_session,
        USER,
        document,
        brain=_brain(
            {
                "sections": [
                    {
                        "name": "B",
                        "questions_offered": 5,
                        # A model claiming more required than offered would push
                        # attemptable marks above printed, which is nonsense.
                        "questions_required": 9,
                        "marks_per_question": 20,
                    }
                ],
                "questions": [
                    {
                        "question_number": "Three",
                        "subpart": "a",
                        "text": "q",
                        "marks": 6,
                        "section": "B",
                    }
                ],
            }
        ),
    )
    section = (await db_session.scalars(select(PaperSection))).one()
    assert section.questions_required == 5
    assert section.attempt_weight == 1.0


async def test_re_extraction_retires_rows_the_new_pass_did_not_produce(db_session) -> None:
    """Extraction is not deterministic. Without this, a re-run's leftovers
    accumulate and inflate every count and mark total from the paper."""
    course = await _course(db_session)
    document = await _paper(db_session, course, pages=("Question One ...",))

    await extract_questions(
        db_session,
        USER,
        document,
        brain=_brain(
            {
                "questions": [
                    {"question_number": "One", "subpart": "a", "text": "First.", "marks": 6},
                    {"question_number": "One", "subpart": "b", "text": "Second.", "marks": 4},
                ]
            }
        ),
    )
    # A second pass that misses (b) and invents a garbled row instead.
    await extract_questions(
        db_session,
        USER,
        document,
        brain=_brain(
            {
                "questions": [
                    {"question_number": "One", "subpart": "a", "text": "First.", "marks": 6},
                ]
            }
        ),
    )

    live = list(
        (
            await db_session.scalars(
                select(PastPaperQuestion).where(PastPaperQuestion.deleted_at.is_(None))
            )
        ).all()
    )
    assert [(q.subpart, q.marks) for q in live] == [("a", 6)]
    # Retired, not destroyed: a mistaken re-extraction stays recoverable.
    assert len(list((await db_session.scalars(select(PastPaperQuestion))).all())) == 2
