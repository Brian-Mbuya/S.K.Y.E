"""Finding documents that say the same thing.

Identical files are caught by their sha256 at upload. This is the other case:
the same exam paper scanned twice, or downloaded twice from a site that
re-renders the PDF. Different bytes, different hash, same content — and no
ranking can prefer one over the other, because there is nothing to prefer on.

Detection is deterministic and content-based. Nothing here knows a filename, a
course, or a document type: two files called `notes-final-v2.pdf` and
`notes.pdf` group if their text matches and not otherwise, which is the only
rule that keeps working on material nobody has seen yet.

Grouping is not merging. Both documents keep their file, their pages, and their
provenance; either can be opened and cited. The group changes how they are
counted when filling a page of results.
"""

from __future__ import annotations

import logging
import re
from dataclasses import dataclass
from uuid import uuid4

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Document, DocumentPage

logger = logging.getLogger(__name__)

_WORD = re.compile(r"[a-z0-9]+")
# Shingle length. Five words is long enough that agreement is not chance and
# short enough to survive OCR losing a word here and there.
_SHINGLE = 5
# Jaccard similarity above which two documents are the same document.
#
# Set from the gap in the real corpus, which is wider than it looks:
#
#   0.91  two scans of one 21/09/2021 paper      — the same document
#   0.79  a draft and the final version of it    — different dates, different
#   0.77  a 2023 sitting reusing the 2021 paper    page counts, different marks
#   0.03  any two unrelated papers
#
# Everything between 0.7 and 0.8 is a family of papers that share a question
# bank while disagreeing about exactly the facts a student asks — when is it,
# how many pages, what is question five worth. Grouping those would hide one of
# them from every future search. Leaving a real duplicate ungrouped only costs
# a result slot, so the threshold sits above the family and below the copy.
_SAME_DOCUMENT = 0.85
# Below this, two pages within a group are different enough to both be worth
# showing: the papers diverge here even though the documents match overall.
_PAGES_DIFFER = 0.60


def shingles(text: str) -> set[str]:
    """Overlapping word runs. Robust to reordering and to small OCR damage in a
    way that comparing whole strings is not."""
    words = _WORD.findall(text.lower())
    if len(words) < _SHINGLE:
        return {" ".join(words)} if words else set()
    return {" ".join(words[i : i + _SHINGLE]) for i in range(len(words) - _SHINGLE + 1)}


def similarity(left: set[str], right: set[str]) -> float:
    if not left or not right:
        return 0.0
    return len(left & right) / len(left | right)


def same_document(left: str, right: str) -> bool:
    return similarity(shingles(left), shingles(right)) >= _SAME_DOCUMENT


def pages_differ_materially(left: str, right: str) -> bool:
    """Whether two pages from one duplicate group are worth showing separately."""
    return similarity(shingles(left), shingles(right)) < _PAGES_DIFFER


@dataclass
class GroupDecision:
    group_id: str
    canonical_id: str
    matched: str | None  # the document it matched, if any


async def _document_text(session: AsyncSession, document_id: str) -> str:
    pages = await session.scalars(
        select(DocumentPage.text)
        .where(DocumentPage.document_id == document_id)
        .order_by(DocumentPage.page_no)
    )
    return "\n".join(page for page in pages.all() if page)


async def assign_duplicate_group(
    session: AsyncSession, document: Document, *, user_id: str
) -> GroupDecision | None:
    """Put a freshly ingested document in a group with anything it duplicates.

    Returns None when there is no text to compare — an image-only upload whose
    OCR found nothing has no content to be a duplicate *of*.
    """
    text = await _document_text(session, document.id)
    if not text.strip():
        return None
    fingerprint = shingles(text)
    if not fingerprint:
        return None

    others = list(
        (
            await session.scalars(
                select(Document).where(
                    Document.user_id == user_id,
                    Document.id != document.id,
                    Document.deleted_at.is_(None),
                )
            )
        ).all()
    )

    for other in others:
        other_text = await _document_text(session, other.id)
        if not other_text.strip():
            continue
        if similarity(fingerprint, shingles(other_text)) < _SAME_DOCUMENT:
            continue

        # Join the group the match is already in, or start one holding both.
        group_id = other.duplicate_group_id or uuid4().hex
        canonical = other.canonical_document_id or other.id
        if other.duplicate_group_id is None:
            other.duplicate_group_id = group_id
            other.canonical_document_id = canonical
        document.duplicate_group_id = group_id
        document.canonical_document_id = canonical
        await session.flush()
        logger.info("documents: %s duplicates %s (group %s)", document.id, other.id, group_id[:8])
        return GroupDecision(group_id=group_id, canonical_id=canonical, matched=other.id)

    return None


async def regroup_all(session: AsyncSession, user_id: str) -> int:
    """Re-run detection across every document, for material ingested before
    grouping existed. Returns how many documents ended up in a group."""
    documents = list(
        (
            await session.scalars(
                select(Document)
                .where(Document.user_id == user_id, Document.deleted_at.is_(None))
                .order_by(Document.created_at)
            )
        ).all()
    )
    texts = {d.id: await _document_text(session, d.id) for d in documents}
    for document in documents:
        document.duplicate_group_id = None
        document.canonical_document_id = None

    grouped = 0
    for index, document in enumerate(documents):
        if document.duplicate_group_id is not None:
            continue
        fingerprint = shingles(texts[document.id])
        if not fingerprint:
            continue
        members = [
            other
            for other in documents[index + 1 :]
            if other.duplicate_group_id is None
            and similarity(fingerprint, shingles(texts[other.id])) >= _SAME_DOCUMENT
        ]
        if not members:
            continue
        group_id = uuid4().hex
        for member in (document, *members):
            member.duplicate_group_id = group_id
            member.canonical_document_id = document.id
            grouped += 1
        logger.info("documents: group %s holds %d document(s)", group_id[:8], len(members) + 1)

    await session.flush()
    return grouped
