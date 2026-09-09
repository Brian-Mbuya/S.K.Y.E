"""Synthetic fixtures must be invisible to production.

They are indistinguishable from real papers by design — same course code, same
structure, same examination language — which is precisely why nothing may reach
them by accident. A generated paper answering "when is my exam" would be
confident, correctly cited, and false.

Every reader gets a test here. Adding a new one without a filter should break
something.
"""

from __future__ import annotations

import pytest
from sqlalchemy import select

from app.academics.papers import (
    extraction_confidence,
    paper_marks,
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
from app.retrieval.corpus import index_document, search
from app.retrieval.scope import CorpusScope, coerce, document_filter, label
from tests.test_rag import FakeEmbedder

USER = "brian"
REAL_TEXT = "The registration component validates enrollment and records the result. " * 4
FIXTURE_TEXT = "The registration component validates enrollment and records the result. " * 4


async def _course(session, code="COSC 434") -> Course:
    course = Course(user_id=USER, code=code, title="Component Based", semester="SEM1-26/27")
    session.add(course)
    await session.flush()
    return course


async def _document(session, course, *, filename, synthetic: bool, text: str) -> Document:
    document = Document(
        user_id=USER,
        filename=filename,
        sha256=filename,
        doc_type="past_paper",
        course_id=course.id,
        synthetic=synthetic,
        source_kind="synthetic_fixture" if synthetic else "user_upload",
        authority="non_authoritative" if synthetic else "user",
        collection_id="COSC434-SYNTH-PHASE6-V01" if synthetic else None,
    )
    session.add(document)
    await session.flush()
    session.add(DocumentPage(document_id=document.id, page_no=1, text=text, ocr_engine="none"))
    await session.flush()
    return document


# --- the filter itself ------------------------------------------------------


def test_production_is_the_default_for_anything_unrecognised() -> None:
    """Fail closed. A bad scope value must never widen the corpus."""
    assert coerce(None) is CorpusScope.PRODUCTION
    assert coerce("nonsense") is CorpusScope.PRODUCTION
    assert coerce("fixture") is CorpusScope.FIXTURE
    assert coerce(CorpusScope.ALL) is CorpusScope.ALL


def test_a_synthetic_document_carries_a_warning_label() -> None:
    """Synthetic status has to survive into the answer, not just the query."""
    assert label(Document(user_id=USER, filename="f", sha256="f", synthetic=True)) is not None
    assert label(Document(user_id=USER, filename="f", sha256="f", synthetic=False)) is None


def test_the_filter_is_not_a_no_op_in_production() -> None:
    assert str(document_filter(CorpusScope.PRODUCTION)) != str(document_filter(CorpusScope.ALL))


# --- retrieval --------------------------------------------------------------


async def test_retrieval_never_returns_a_fixture_by_default(db_session) -> None:
    course = await _course(db_session)
    real = await _document(db_session, course, filename="real.pdf", synthetic=False, text=REAL_TEXT)
    fixture = await _document(
        db_session, course, filename="fixture.pdf", synthetic=True, text=FIXTURE_TEXT
    )
    for document in (real, fixture):
        await index_document(db_session, document, embedder=FakeEmbedder())
    await db_session.commit()

    hits = await search(db_session, USER, "registration component", embedder=FakeEmbedder())
    assert hits, "the real document should still be found"
    assert {h.document_title for h in hits} == {"real.pdf"}


async def test_fixture_scope_returns_only_fixtures(db_session) -> None:
    course = await _course(db_session)
    real = await _document(db_session, course, filename="real.pdf", synthetic=False, text=REAL_TEXT)
    fixture = await _document(
        db_session, course, filename="fixture.pdf", synthetic=True, text=FIXTURE_TEXT
    )
    for document in (real, fixture):
        await index_document(db_session, document, embedder=FakeEmbedder())
    await db_session.commit()

    hits = await search(
        db_session,
        USER,
        "registration component",
        embedder=FakeEmbedder(),
        scope=CorpusScope.FIXTURE,
    )
    assert {h.document_title for h in hits} == {"fixture.pdf"}


# --- analytics --------------------------------------------------------------


async def _classified(db_session, course, document, *, marks=20, mapping_verified=True):
    taxonomy = TopicTaxonomy(
        user_id=USER, course_id=course.id, status="approved", derived_from="manual"
    )
    db_session.add(taxonomy)
    await db_session.flush()
    topic = UnitTopic(
        user_id=USER, taxonomy_id=taxonomy.id, course_id=course.id, name="CORBA and CCM"
    )
    db_session.add(topic)
    await db_session.flush()
    question = PastPaperQuestion(
        user_id=USER,
        document_id=document.id,
        course_id=course.id,
        question_number="One",
        text="Describe CORBA.",
        marks=marks,
        verified_by_user=True,
    )
    db_session.add(question)
    await db_session.flush()
    db_session.add(
        QuestionTopic(
            user_id=USER,
            question_id=question.id,
            topic_id=topic.id,
            confidence=1.0,
            verified_by_user=mapping_verified,
        )
    )
    await db_session.flush()
    return topic, question


async def test_signals_ignore_fixtures_by_default(db_session) -> None:
    """A synthetic paper must not tell Brian what to revise."""
    course = await _course(db_session)
    fixture = await _document(
        db_session, course, filename="fixture.pdf", synthetic=True, text=FIXTURE_TEXT
    )
    await _classified(db_session, course, fixture)
    await db_session.commit()

    assert await topic_signals(db_session, USER, course.id) == []
    assert await papers_analysed(db_session, USER, course.id) == 0
    # And are visible when asked for by name.
    assert await topic_signals(db_session, USER, course.id, scope=CorpusScope.FIXTURE)
    assert await papers_analysed(db_session, USER, course.id, scope=CorpusScope.FIXTURE) == 1


async def test_the_review_queue_and_dashboard_are_scoped_too(db_session) -> None:
    course = await _course(db_session)
    fixture = await _document(
        db_session, course, filename="fixture.pdf", synthetic=True, text=FIXTURE_TEXT
    )
    _topic, question = await _classified(db_session, course, fixture, mapping_verified=False)
    question.verified_by_user = False
    await db_session.commit()

    assert await review_queue(db_session, USER, course.id) == []
    assert (await extraction_confidence(db_session, USER, course.id)).questions == 0
    assert await review_queue(db_session, USER, course.id, scope=CorpusScope.FIXTURE)


async def test_a_real_paper_is_unaffected_by_any_of_this(db_session) -> None:
    course = await _course(db_session)
    real = await _document(db_session, course, filename="real.pdf", synthetic=False, text=REAL_TEXT)
    await _classified(db_session, course, real)
    await db_session.commit()

    signals = await topic_signals(db_session, USER, course.id)
    assert [s.topic for s in signals] == ["CORBA and CCM"]
    assert await papers_analysed(db_session, USER, course.id) == 1


# --- printed versus attemptable marks ---------------------------------------


async def test_a_paper_can_print_more_marks_than_anyone_attempts(db_session) -> None:
    """The synthetic paper's structure: Section A compulsory 40, Section B
    offers five twenty-mark questions and requires three. 140 printed, 100
    attemptable."""
    course = await _course(db_session)
    document = await _document(
        db_session, course, filename="paper.pdf", synthetic=True, text=FIXTURE_TEXT
    )
    db_session.add_all(
        [
            PaperSection(
                user_id=USER,
                document_id=document.id,
                name="A",
                questions_offered=2,
                questions_required=2,
                marks_per_question=20,
            ),
            PaperSection(
                user_id=USER,
                document_id=document.id,
                name="B",
                questions_offered=5,
                questions_required=3,
                marks_per_question=20,
            ),
        ]
    )
    for number in ("1", "2"):
        db_session.add(
            PastPaperQuestion(
                user_id=USER,
                document_id=document.id,
                course_id=course.id,
                question_number=number,
                text="compulsory",
                marks=20,
                section="A",
                optional=False,
            )
        )
    for number in ("3", "4", "5", "6", "7"):
        db_session.add(
            PastPaperQuestion(
                user_id=USER,
                document_id=document.id,
                course_id=course.id,
                question_number=number,
                text="optional",
                marks=20,
                section="B",
                optional=True,
            )
        )
    await db_session.commit()

    marks = await paper_marks(db_session, USER, document.id)
    assert marks.printed == 140
    assert marks.attemptable == 100
    assert marks.optional_marks == 40


async def test_an_optional_topic_is_discounted_against_a_compulsory_one(db_session) -> None:
    """Twenty printed marks in a three-of-five section are not worth the same
    as twenty marks nobody can avoid."""
    course = await _course(db_session)
    document = await _document(
        db_session, course, filename="paper.pdf", synthetic=False, text=REAL_TEXT
    )
    db_session.add(
        PaperSection(
            user_id=USER,
            document_id=document.id,
            name="B",
            questions_offered=5,
            questions_required=3,
            marks_per_question=20,
        )
    )
    taxonomy = TopicTaxonomy(
        user_id=USER, course_id=course.id, status="approved", derived_from="manual"
    )
    db_session.add(taxonomy)
    await db_session.flush()
    topics = [
        UnitTopic(user_id=USER, taxonomy_id=taxonomy.id, course_id=course.id, name=name)
        for name in ("Compulsory topic", "Optional topic")
    ]
    db_session.add_all(topics)
    await db_session.flush()

    for topic, section, optional in ((topics[0], "A", False), (topics[1], "B", True)):
        question = PastPaperQuestion(
            user_id=USER,
            document_id=document.id,
            course_id=course.id,
            question_number=topic.name,
            text="q",
            marks=20,
            section=section,
            optional=optional,
            verified_by_user=True,
        )
        db_session.add(question)
        await db_session.flush()
        db_session.add(
            QuestionTopic(
                user_id=USER,
                question_id=question.id,
                topic_id=topic.id,
                confidence=1.0,
                verified_by_user=True,
            )
        )
    await db_session.commit()

    signals = {s.topic: s for s in await topic_signals(db_session, USER, course.id)}
    assert signals["Compulsory topic"].printed_weight == 20.0
    assert signals["Compulsory topic"].attemptable_weight == 20.0
    assert signals["Optional topic"].printed_weight == 20.0
    assert signals["Optional topic"].attemptable_weight == pytest.approx(12.0)
    # And the compulsory topic therefore ranks first despite equal printed marks.
    assert [s.topic for s in await topic_signals(db_session, USER, course.id)][0] == (
        "Compulsory topic"
    )


async def test_a_paper_with_no_recorded_sections_behaves_as_before(db_session) -> None:
    course = await _course(db_session)
    document = await _document(
        db_session, course, filename="plain.pdf", synthetic=False, text=REAL_TEXT
    )
    db_session.add(
        PastPaperQuestion(
            user_id=USER,
            document_id=document.id,
            course_id=course.id,
            question_number="One",
            text="q",
            marks=30,
        )
    )
    await db_session.commit()

    marks = await paper_marks(db_session, USER, document.id)
    assert marks.printed == marks.attemptable == 30


async def test_required_can_never_exceed_offered(db_session) -> None:
    """Otherwise attemptable could exceed printed, which is nonsense."""
    section = PaperSection(
        user_id=USER, document_id="d", name="B", questions_offered=5, questions_required=3
    )
    assert section.attempt_weight == pytest.approx(0.6)
    section.questions_required = 99
    assert section.attempt_weight == 1.0


# --- the library listing ----------------------------------------------------


async def test_the_document_library_hides_fixtures(db_session) -> None:
    course = await _course(db_session)
    await _document(db_session, course, filename="real.pdf", synthetic=False, text=REAL_TEXT)
    await _document(db_session, course, filename="fixture.pdf", synthetic=True, text=FIXTURE_TEXT)
    await db_session.commit()

    rows = list(
        (
            await db_session.scalars(
                select(Document).where(document_filter(CorpusScope.PRODUCTION))
            )
        ).all()
    )
    assert [d.filename for d in rows] == ["real.pdf"]


# --- fixture units must not reach a real list ------------------------------------


def test_the_course_filter_excludes_the_fixture_semester() -> None:
    """Eight units when there are seven is a credibility bug, not a cosmetic one.

    The document boundary isolated fixture *material* from retrieval but left
    the fixture *course* in the unit list, the dashboard and the planner's
    candidates — so every count derived from that list was quietly wrong, and a
    wrong count is what makes a user stop believing the rest of the screen.
    """
    from app.retrieval.scope import FIXTURE_SEMESTER, CorpusScope, course_filter

    production = str(course_filter(CorpusScope.PRODUCTION))
    fixture = str(course_filter(CorpusScope.FIXTURE))

    assert "!=" in production, "production must exclude, not include"
    assert "=" in fixture
    assert FIXTURE_SEMESTER == "FIXTURE"


def test_the_marker_is_structural_rather_than_a_title_substring() -> None:
    """Renaming the fixture course must not smuggle it back into the list."""
    from app.retrieval.scope import course_filter

    clause = str(course_filter())
    assert "semester" in clause
    assert "title" not in clause
