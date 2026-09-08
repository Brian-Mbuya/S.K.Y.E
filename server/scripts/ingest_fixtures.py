"""Ingest a synthetic fixture pack into its own namespace.

Every document written here is marked `synthetic=True` before it is committed,
so it is invisible to retrieval, chat, analytics, signals and the benchmark from
the moment it exists. There is no window in which a fixture is an ordinary
document.

The fixture course is separate from the real unit and carries its own taxonomy.
Approving topics for the fixture course says nothing about the real COSC 434,
which stays unapproved until genuine material arrives.

    uv run python -m scripts.ingest_fixtures --dir <pack> --unit "COSC 434 (FIXTURE)"
    uv run python -m scripts.ingest_fixtures --dir <pack> --apply
"""

from __future__ import annotations

import argparse
import asyncio
import hashlib
import re
from pathlib import Path

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import SessionLocal
from app.memory.embeddings import get_embedder
from app.models import Course, Document, DocumentPage
from app.retrieval.corpus import index_document
from app.retrieval.duplicates import assign_duplicate_group
from app.retrieval.scope import NON_AUTHORITATIVE, SYNTHETIC_SOURCE_KIND

# The pack marks logical pages with an HTML comment. Honouring them keeps a
# citation to "page 20" meaning the same thing in the Markdown and the PDF.
PAGE_MARKER = re.compile(r"<!--\s*PAGE:\s*([A-Za-z0-9\-]+)\s*-->")

# Filename stem -> what the document actually is, so retrieval and chunking
# treat a syllabus as notes and a paper as a paper.
DOC_TYPES = {
    "COSC434_Synthetic_Mini_Syllabus": "syllabus",
    "COSC434_Synthetic_Lecture_Notes": "lecture_notes",
    "COSC434_Synthetic_Past_Paper_and_Marking_Guide": "past_paper",
    "COSC434_Synthetic_Topic_Taxonomy_Approval_Sheet": "other",
    "README": "other",
}

COLLECTION_ID = "COSC434-SYNTH-PHASE6-V01"


def split_pages(text: str) -> list[tuple[str, str]]:
    """Split on the pack's page markers. Returns (page_id, body) in order."""
    matches = list(PAGE_MARKER.finditer(text))
    if not matches:
        return [("", text)]
    pages: list[tuple[str, str]] = []
    for index, match in enumerate(matches):
        start = match.end()
        end = matches[index + 1].start() if index + 1 < len(matches) else len(text)
        pages.append((match.group(1), text[start:end].strip()))
    return pages


async def fixture_course(session: AsyncSession, user_id: str, code: str) -> Course:
    """The fixture unit. Deliberately not the real one.

    It carries a semester of its own so it cannot appear in the current
    semester's timetable, unit list or planner.
    """
    existing = (
        await session.scalars(
            select(Course).where(
                Course.user_id == user_id, Course.code == code, Course.deleted_at.is_(None)
            )
        )
    ).one_or_none()
    if existing is not None:
        return existing
    course = Course(
        user_id=user_id,
        code=code,
        title="Component Based Architectures (synthetic fixture)",
        semester="FIXTURE",
    )
    session.add(course)
    await session.flush()
    return course


async def ingest_file(
    session: AsyncSession, user_id: str, course: Course, path: Path, body: str
) -> Document | None:
    """``body`` is read by the caller: file IO does not belong in a coroutine."""
    digest = hashlib.sha256(body.encode("utf-8")).hexdigest()

    existing = (
        await session.scalars(
            select(Document).where(Document.user_id == user_id, Document.sha256 == digest)
        )
    ).one_or_none()
    if existing is not None:
        return None

    pages = split_pages(body)
    document = Document(
        user_id=user_id,
        filename=path.name,
        sha256=digest,
        doc_type=DOC_TYPES.get(path.stem, "other"),
        course_id=course.id,
        content_type="text/markdown",
        ocr_status="done",
        page_count=len(pages),
        size_bytes=len(body.encode("utf-8")),
        # Set before the flush, never patched afterwards: there must be no
        # moment at which this row looks like ordinary course material.
        synthetic=True,
        source_kind=SYNTHETIC_SOURCE_KIND,
        authority=NON_AUTHORITATIVE,
        collection_id=COLLECTION_ID,
    )
    session.add(document)
    await session.flush()

    for page_no, (_page_id, text) in enumerate(pages, start=1):
        session.add(
            DocumentPage(
                document_id=document.id,
                page_no=page_no,
                text=text,
                ocr_engine="none",
            )
        )
    await session.flush()
    return document


async def adopt_group_siblings(session: AsyncSession, user_id: str) -> list[Document]:
    """Mark anything content-identical to a fixture as a fixture.

    The pack ships as Markdown and PDF, and the PDFs had already been uploaded
    through the app as ordinary documents — one of them typed `course_outline`,
    which would have satisfied the taxonomy proposer's "not past papers only"
    guard with generated material.

    Duplicate grouping is what makes this safe to automate: a document in the
    same group as a fixture has the same text, so calling it a fixture is a
    statement about its content rather than a guess from its name.
    """
    documents = list(
        (
            await session.scalars(
                select(Document).where(
                    Document.user_id == user_id,
                    Document.deleted_at.is_(None),
                    Document.duplicate_group_id.is_not(None),
                )
            )
        ).all()
    )
    fixture_groups = {d.duplicate_group_id for d in documents if d.synthetic}
    adopted = []
    for document in documents:
        if document.synthetic or document.duplicate_group_id not in fixture_groups:
            continue
        document.synthetic = True
        document.source_kind = SYNTHETIC_SOURCE_KIND
        document.authority = NON_AUTHORITATIVE
        document.collection_id = COLLECTION_ID
        adopted.append(document)
    await session.flush()
    return adopted


async def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dir", required=True, type=Path, help="the fixture pack directory")
    parser.add_argument("--unit", default="COSC 434 (FIXTURE)", help="fixture course code")
    parser.add_argument("--apply", action="store_true", help="commit the ingestion")
    args = parser.parse_args()
    settings = get_settings()
    user_id = settings.jarvis_user_id

    files = sorted(args.dir.glob("*.md"))
    if not files:
        print(f"No .md files in {args.dir}")
        return 1

    async with SessionLocal() as session:
        course = await fixture_course(session, user_id, args.unit)
        embedder = get_embedder(settings)

        ingested = 0
        for path in files:
            document = await ingest_file(
                session, user_id, course, path, path.read_text(encoding="utf-8")
            )
            if document is None:
                print(f"  skip     {path.name} (already ingested)")
                continue
            chunks = await index_document(session, document, embedder=embedder)
            group = await assign_duplicate_group(session, document, user_id=user_id)
            note = f" [duplicate of {group.matched[:8]}]" if group else ""
            print(
                f"  ingest   {path.name}  {document.doc_type:14} "
                f"{document.page_count:2} pages, {chunks:3} chunks{note}"
            )
            ingested += 1

        adopted = await adopt_group_siblings(session, user_id)
        for document in adopted:
            print(f"  adopt    {document.filename} (identical to an ingested fixture)")

        print(
            f"\n{ingested} ingested, {len(adopted)} adopted into "
            f"{course.code} ({course.id[:8]}), all synthetic=True"
        )
        if args.apply:
            await session.commit()
            print("committed")
        else:
            print("dry run; pass --apply to commit")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
