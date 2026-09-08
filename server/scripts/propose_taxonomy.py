"""Propose a topic taxonomy for a unit from the material actually uploaded.

The output is a **draft**. Nothing classifies against it until a human approves
it, because a topic list is not a neutral container: every "this topic carries
30% of the marks" claim is relative to it, and a topic that exists only because
one exam happened to ask about it will report itself as important forever.

Sources are ranked, and the rank is recorded on the draft:

    syllabus > lecture notes > curriculum description > other > past papers

Past papers may *contribute* topics but are never the sole source — a taxonomy
built only from previous exams is a taxonomy of what was examined before, not
of what the unit covers, and using it to predict what matters is circular.
When nothing else exists, this refuses to write a draft unless you pass
--allow-papers-only, and marks the result so nobody forgets.

    uv run python -m scripts.propose_taxonomy --unit "COSC 434"
    uv run python -m scripts.propose_taxonomy --unit "COSC 434" --apply
"""

from __future__ import annotations

import argparse
import asyncio

from pydantic import BaseModel, Field
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.setup_service import resolve_course
from app.brain.model_config import build_brain
from app.config import get_settings
from app.db import SessionLocal
from app.models import Document, DocumentPage, TopicTaxonomy, UnitTopic

# Best first. A syllabus states what the unit covers; a past paper only shows
# what one examiner chose once.
PREFERENCE = ["syllabus", "outline", "lecture_notes", "curriculum", "notes", "other", "past_paper"]


class ProposedTopic(BaseModel):
    name: str = Field(description="A syllabus-style topic name. Two to five words.")
    description: str = Field(default="", description="One line on what it covers.")


class ProposedTaxonomy(BaseModel):
    topics: list[ProposedTopic] = Field(default_factory=list)


_PROMPT = """You are drafting the topic list for a university unit, from the
unit's own material.

Rules:
- Topics are the things the unit teaches, at the granularity a syllabus would
  use: "CORBA and CCM components", not "question 3b" and not "computing".
- Derive them from the material given. Do not add topics you expect a unit of
  this name to cover but which the material never mentions.
- Merge duplicates and near-duplicates into one topic.
- Aim for 8 to 20 topics. Fewer means the signal cannot discriminate; more and
  every topic looks rare.
- Name topics as subject matter, never as exam artefacts.
"""


async def _material(session: AsyncSession, user_id: str, course_id: str) -> list[Document]:
    return list(
        (
            await session.scalars(
                select(Document).where(
                    Document.user_id == user_id,
                    Document.course_id == course_id,
                    Document.deleted_at.is_(None),
                )
            )
        ).all()
    )


async def _text_of(session: AsyncSession, document: Document, limit: int = 6000) -> str:
    pages = await session.scalars(
        select(DocumentPage.text)
        .where(DocumentPage.document_id == document.id)
        .order_by(DocumentPage.page_no)
    )
    return "\n".join(page for page in pages.all() if page)[:limit]


def _rank(document: Document) -> int:
    try:
        return PREFERENCE.index(document.doc_type)
    except ValueError:
        return len(PREFERENCE)


async def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--unit", required=True, help="unit code or title")
    parser.add_argument("--apply", action="store_true", help="save the draft")
    parser.add_argument(
        "--allow-papers-only",
        action="store_true",
        help="draft from past papers alone, accepting the bias",
    )
    args = parser.parse_args()
    settings = get_settings()

    async with SessionLocal() as session:
        course = await resolve_course(session, settings.jarvis_user_id, args.unit)
        documents = sorted(await _material(session, settings.jarvis_user_id, course.id), key=_rank)
        if not documents:
            print(f"No material is linked to {course.code}. Upload something first.")
            return 1

        # One scan per duplicate group: two copies of a paper are not two
        # sources, and letting both in would make their topics look commoner.
        seen_groups: set[str] = set()
        chosen: list[Document] = []
        for document in documents:
            key = document.duplicate_group_id
            if key and key in seen_groups:
                continue
            if key:
                seen_groups.add(key)
            chosen.append(document)

        kinds = {d.doc_type for d in chosen}
        other_than_papers = kinds - {"past_paper"}
        print(f"{course.code} — {len(chosen)} document(s): {', '.join(sorted(kinds))}")

        if not other_than_papers and not args.allow_papers_only:
            print(
                "\nEvery document linked to this unit is a past paper. A taxonomy built\n"
                "only from previous exams describes what was examined, not what the unit\n"
                "covers, and using it to judge what matters is circular.\n\n"
                "Upload a syllabus, course outline or lecture notes — or re-run with\n"
                "--allow-papers-only to draft anyway and carry the bias knowingly."
            )
            return 2

        blocks = []
        for document in chosen:
            text = await _text_of(session, document)
            if text.strip():
                blocks.append(f"[{document.doc_type}: {document.filename}]\n{text}")

        brain = await build_brain(session, settings)
        proposal = await brain.reason(
            [
                {"role": "system", "content": _PROMPT},
                {
                    "role": "user",
                    "content": f"Unit: {course.code} — {course.title}\n\n"
                    + "\n\n".join(blocks)[:60000],
                },
            ],
            response_model=ProposedTaxonomy,
            role="extraction",
        )

        derived = "past_paper" if not other_than_papers else "+".join(sorted(kinds))
        print(f"\nProposed ({len(proposal.topics)} topics, derived from {derived}):\n")
        for index, topic in enumerate(proposal.topics, start=1):
            print(f"{index:2}. {topic.name}")
            if topic.description:
                print(f"    {topic.description}")

        if not args.apply:
            print("\nDraft not saved. Re-run with --apply to store it for review.")
            return 0

        version = (
            await session.scalar(
                select(TopicTaxonomy.version)
                .where(TopicTaxonomy.course_id == course.id)
                .order_by(TopicTaxonomy.version.desc())
                .limit(1)
            )
            or 0
        ) + 1
        taxonomy = TopicTaxonomy(
            user_id=settings.jarvis_user_id,
            course_id=course.id,
            version=version,
            status="draft",
            derived_from=derived,
            note=f"Drafted from {len(chosen)} document(s): "
            + ", ".join(d.filename for d in chosen),
        )
        session.add(taxonomy)
        await session.flush()
        for ordinal, topic in enumerate(proposal.topics):
            session.add(
                UnitTopic(
                    user_id=settings.jarvis_user_id,
                    taxonomy_id=taxonomy.id,
                    course_id=course.id,
                    name=topic.name,
                    description=topic.description or None,
                    provenance=[d.filename for d in chosen],
                    ordinal=ordinal,
                )
            )
        await session.commit()
        print(f"\nSaved as draft v{version} ({taxonomy.id}). Approve it before classifying.")
        return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
