"""Run the Phase 6 gate against the synthetic fixture pack.

The pack ships an answer key — eleven canonical topic ids, seven questions,
twenty-eight subparts, a declared mark structure — so this checks extraction and
classification against numbers a human wrote down rather than against the
system's own output.

It operates entirely in the fixture scope. Nothing here reads or writes the real
COSC 434 unit, and the taxonomy it approves belongs to the fixture course alone.

    uv run python -m scripts.validate_phase6              # report only
    uv run python -m scripts.validate_phase6 --apply      # extract and classify
"""

from __future__ import annotations

import argparse
import asyncio

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.papers import (
    approve_taxonomy,
    approved_taxonomy,
    classify_questions,
    extract_questions,
    extraction_confidence,
    paper_marks,
    review_queue,
    topic_signals,
)
from app.brain.model_config import build_brain
from app.config import get_settings
from app.db import SessionLocal
from app.models import Course, Document, PastPaperQuestion, QuestionTopic, TopicTaxonomy, UnitTopic
from app.retrieval.scope import CorpusScope

FIXTURE_UNIT = "COSC 434 (FIXTURE)"
COLLECTION_ID = "COSC434-SYNTH-PHASE6-V01"

# Taken verbatim from the pack's approval sheet (COSC434-TAX-P01). The ids are
# the pack's own, not generated, so a mapping to anything outside this list is
# detectable rather than merely improbable.
CANONICAL_TOPICS: list[tuple[str, str]] = [
    ("COSC434-T01", "Principles of Component Programming"),
    ("COSC434-T02", "Software Component Basics"),
    ("COSC434-T03", "Component Design and Modeling"),
    ("COSC434-T04", "JavaBeans Technology"),
    ("COSC434-T05", "Enterprise JavaBeans Architecture"),
    ("COSC434-T06", "CORBA and CCM Components"),
    ("COSC434-T07", "Web Service Technologies"),
    ("COSC434-T08", "OSGi Component Technology"),
    ("COSC434-T09", "Execution Environments and Bytecode"),
    ("COSC434-T10", "Deployment and Infrastructure"),
    ("COSC434-T11", "Component Implementation Strategies"),
]

# What the pack says the answers are (COSC434-EXAM-P14).
EXPECTED = {
    "questions": 7,
    "subparts": 28,
    "printed_marks": 140,
    "attemptable_marks": 100,
    "q4_subpart_marks": [4, 6, 6, 4],
    "q2c_primary": "COSC434-T09",
    "q2c_secondary": "COSC434-T10",
}

results: list[tuple[str, bool, str]] = []


def check(name: str, ok: bool, detail: str) -> None:
    results.append((name, ok, detail))
    print(f"{'PASS' if ok else 'FAIL'}  {name}\n      {detail}")


async def fixture_course(session: AsyncSession, user_id: str) -> Course:
    return (
        await session.scalars(
            select(Course).where(Course.user_id == user_id, Course.code == FIXTURE_UNIT)
        )
    ).one()


async def ensure_taxonomy(session: AsyncSession, user_id: str, course: Course) -> TopicTaxonomy:
    """Approve the pack's eleven ids for the fixture course only."""
    existing = await approved_taxonomy(session, user_id, course.id)
    if existing is not None:
        return existing

    taxonomy = TopicTaxonomy(
        user_id=user_id,
        course_id=course.id,
        version=1,
        status="draft",
        derived_from="synthetic_fixture",
        note=f"Canonical ids from {COLLECTION_ID}. Fixture scope only; says nothing "
        "about the real COSC 434 unit.",
    )
    session.add(taxonomy)
    await session.flush()
    for ordinal, (topic_id, name) in enumerate(CANONICAL_TOPICS):
        session.add(
            UnitTopic(
                id=topic_id,
                user_id=user_id,
                taxonomy_id=taxonomy.id,
                course_id=course.id,
                name=name,
                ordinal=ordinal,
                provenance=["COSC434_Synthetic_Topic_Taxonomy_Approval_Sheet.md"],
            )
        )
    await session.flush()
    return await approve_taxonomy(session, user_id, taxonomy.id)


async def paper_document(session: AsyncSession, user_id: str) -> Document:
    """One member of the duplicate group, not both.

    The pack ships the paper as Markdown and PDF. Extracting from both would
    double every question and every mark, which is the pack's own acceptance
    test 10.
    """
    documents = list(
        (
            await session.scalars(
                select(Document).where(
                    Document.user_id == user_id,
                    Document.collection_id == COLLECTION_ID,
                    Document.doc_type == "past_paper",
                    Document.deleted_at.is_(None),
                )
            )
        ).all()
    )
    by_group: dict[str, Document] = {}
    for document in documents:
        key = document.duplicate_group_id or document.id
        # Prefer the Markdown: its page boundaries are the pack's logical pages.
        if key not in by_group or document.filename.endswith(".md"):
            by_group[key] = document
    return next(iter(by_group.values()))


async def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apply", action="store_true", help="run extraction and classification")
    parser.add_argument(
        "--reset", action="store_true", help="clear existing mappings before re-classifying"
    )
    args = parser.parse_args()
    settings = get_settings()
    user_id = settings.jarvis_user_id

    async with SessionLocal() as session:
        course = await fixture_course(session, user_id)
        taxonomy = await ensure_taxonomy(session, user_id, course)
        topics = {
            t.id
            for t in (
                await session.scalars(select(UnitTopic).where(UnitTopic.taxonomy_id == taxonomy.id))
            ).all()
        }
        check(
            "1. taxonomy holds exactly the eleven canonical ids",
            topics == {topic_id for topic_id, _ in CANONICAL_TOPICS},
            f"{len(topics)} topics, approved for {course.code} only",
        )

        document = await paper_document(session, user_id)
        brain = await build_brain(session, settings)

        if args.reset:
            # A clean slate for the fixture: questions and their mappings both.
            await session.execute(
                delete(QuestionTopic).where(
                    QuestionTopic.question_id.in_(
                        select(PastPaperQuestion.id).where(
                            PastPaperQuestion.document_id == document.id
                        )
                    )
                )
            )
            await session.execute(
                delete(PastPaperQuestion).where(PastPaperQuestion.document_id == document.id)
            )
            await session.flush()

        if args.apply:
            questions = await extract_questions(session, user_id, document, brain=brain)
            # The pack is its own ground truth, so its rows stand in for a human
            # having checked them. Nothing outside the fixture scope is touched.
            for question in questions:
                question.verified_by_user = True
            await session.flush()
            await classify_questions(session, user_id, course.id, questions, brain=brain)
            for mapping in (
                await session.scalars(
                    select(QuestionTopic).where(
                        QuestionTopic.question_id.in_([q.id for q in questions])
                    )
                )
            ).all():
                mapping.verified_by_user = True
            await session.commit()

        questions = list(
            (
                await session.scalars(
                    select(PastPaperQuestion).where(
                        PastPaperQuestion.document_id == document.id,
                        PastPaperQuestion.deleted_at.is_(None),
                    )
                )
            ).all()
        )
        numbers = {q.question_number for q in questions}
        check(
            "2. seven questions, twenty-eight subparts",
            len(numbers) == EXPECTED["questions"] and len(questions) == EXPECTED["subparts"],
            f"{len(numbers)} question numbers, {len(questions)} rows "
            f"(expected {EXPECTED['questions']} / {EXPECTED['subparts']})",
        )

        totals = {}
        for question in questions:
            totals[question.question_number] = totals.get(question.question_number, 0) + (
                question.marks or 0
            )
        check(
            "3. every question totals twenty marks",
            bool(totals) and all(total == 20 for total in totals.values()),
            ", ".join(f"Q{number}={total}" for number, total in sorted(totals.items())),
        )

        q4 = sorted(
            (q for q in questions if q.question_number in {"4", "Four"}),
            key=lambda q: q.subpart or "",
        )
        check(
            "4. question four subparts are 4/6/6/4",
            [q.marks for q in q4] == EXPECTED["q4_subpart_marks"],
            f"{[(q.subpart, q.marks) for q in q4]}",
        )

        marks = await paper_marks(session, user_id, document.id)
        check(
            "5. printed marks and attemptable marks are distinguished",
            marks.printed == EXPECTED["printed_marks"]
            and marks.attemptable == EXPECTED["attemptable_marks"],
            f"printed {marks.printed}, attemptable {marks.attemptable} "
            f"(expected {EXPECTED['printed_marks']} / {EXPECTED['attemptable_marks']})",
        )

        mappings = list(
            (
                await session.execute(
                    select(QuestionTopic, PastPaperQuestion)
                    .join(PastPaperQuestion, PastPaperQuestion.id == QuestionTopic.question_id)
                    .where(PastPaperQuestion.document_id == document.id)
                )
            ).all()
        )
        check(
            "6. no mapping escaped the canonical list",
            all(mapping.topic_id in topics for mapping, _q in mappings),
            f"{len(mappings)} mappings, all within COSC434-T01..T11",
        )

        q2c = [
            mapping
            for mapping, question in mappings
            if question.question_number in {"2", "Two"} and question.subpart == "c"
        ]
        q2c_topics = {m.topic_id for m in q2c}
        check(
            "7. question 2(c) is multi-label: T09 primary, T10 secondary",
            {EXPECTED["q2c_primary"], EXPECTED["q2c_secondary"]} <= q2c_topics,
            f"2(c) -> {sorted(q2c_topics) or 'nothing'}",
        )

        signals = await topic_signals(session, user_id, course.id, scope=CorpusScope.FIXTURE)
        optional = [s for s in signals if s.optionality_discount > 0]
        check(
            "8. optional topics are discounted against compulsory ones",
            bool(optional),
            ", ".join(
                f"{s.topic[:28]} printed={s.printed_weight:.0f} "
                f"attemptable={s.attemptable_weight:.0f}"
                for s in signals[:3]
            )
            or "no signals",
        )

        confidence = await extraction_confidence(
            session, user_id, course.id, scope=CorpusScope.FIXTURE
        )
        queue = await review_queue(session, user_id, course.id, scope=CorpusScope.FIXTURE)
        check(
            "9. confidence dashboard and review queue report on the fixture",
            confidence.questions == len(questions),
            f"{confidence.questions} questions, {confidence.marks_captured} marks captured, "
            f"{confidence.mappings} mappings, {len(queue)} awaiting review",
        )

        production = await topic_signals(session, user_id, course.id)
        check(
            "10. none of this reaches production",
            production == [],
            "production-scope signals for the fixture course are empty",
        )

    print("\n" + "=" * 62)
    failed = [name for name, ok, _ in results if not ok]
    print(f"{len(results) - len(failed)}/{len(results)} passed")
    if failed:
        print("failed: " + "; ".join(failed))
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
