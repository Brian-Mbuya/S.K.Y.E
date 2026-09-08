"""The correction path: review queue, page editing, source access, deletion.

OCR is probabilistic, especially on handwriting. A pipeline that produces text
with no way to check or fix it is a machine for studying the wrong formula, so
the review queue ships with the OCR rather than after it.
"""

from __future__ import annotations

import logging
from datetime import UTC, datetime
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel, Field
from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.config import Settings, get_settings
from app.db import get_session
from app.models import (
    Attempt,
    Document,
    DocumentChunk,
    DocumentPage,
    IngestionJob,
    Question,
    ReviewState,
)
from app.storage import StorageError, get_store

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/documents", tags=["documents-review"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]
Config = Annotated[Settings, Depends(get_settings)]


class PageOut(BaseModel):
    id: str
    page_no: int
    text: str
    ocr_engine: str
    ocr_confidence: float | None
    needs_review: bool
    corrected: bool


class PageCorrection(BaseModel):
    text: str = Field(max_length=200_000)


class JobOut(BaseModel):
    id: str
    document_id: str
    stage: str
    status: str
    attempts: int
    pages_done: int
    pages_total: int
    error: str | None


def _page_out(page: DocumentPage) -> PageOut:
    return PageOut(
        id=page.id,
        page_no=page.page_no,
        text=page.text,
        ocr_engine=page.ocr_engine,
        ocr_confidence=page.ocr_confidence,
        needs_review=page.needs_review,
        corrected=page.original_text is not None,
    )


async def _owned(session: AsyncSession, document_id: str, user_id: str) -> Document:
    doc = await session.get(Document, document_id)
    if doc is None or doc.user_id != user_id or doc.deleted_at is not None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Document not found.")
    return doc


@router.get("/{document_id}/pages", response_model=list[PageOut])
async def list_pages(
    document_id: str, user_id: UserId, session: Db, review_only: bool = False
) -> list[PageOut]:
    """Pages in order. ``review_only`` narrows it to the correction queue."""
    await _owned(session, document_id, user_id)
    stmt = (
        select(DocumentPage)
        .where(DocumentPage.document_id == document_id)
        .order_by(DocumentPage.page_no)
    )
    if review_only:
        stmt = stmt.where(DocumentPage.needs_review.is_(True))
    return [_page_out(page) for page in (await session.scalars(stmt)).all()]


@router.patch("/{document_id}/pages/{page_no}", response_model=PageOut)
async def correct_page(
    document_id: str, page_no: int, body: PageCorrection, user_id: UserId, session: Db
) -> PageOut:
    """Replace a page's text with the human reading of it.

    The machine's attempt is preserved in ``original_text`` so a correction can
    be compared with what it replaced, and so a re-run knows a person has
    already judged this page.
    """
    doc = await _owned(session, document_id, user_id)
    page = (
        await session.scalars(
            select(DocumentPage).where(
                DocumentPage.document_id == document_id, DocumentPage.page_no == page_no
            )
        )
    ).one_or_none()
    if page is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Page not found.")

    if page.original_text is None:
        page.original_text = page.text
    page.text = body.text
    page.ocr_engine = "human"
    page.ocr_confidence = 1.0
    page.needs_review = False
    page.reviewed_at = datetime.now(UTC)

    # The page's text changed, so anything derived from it is stale.
    await session.execute(delete(DocumentChunk).where(DocumentChunk.page_id == page.id))
    await session.flush()

    remaining = (
        await session.execute(
            select(DocumentPage.id).where(
                DocumentPage.document_id == doc.id, DocumentPage.needs_review.is_(True)
            )
        )
    ).first()
    doc.needs_review = remaining is not None
    await session.commit()
    return _page_out(page)


@router.get("/{document_id}/source")
async def document_source(
    document_id: str, user_id: UserId, session: Db, settings: Config
) -> dict[str, str]:
    """A short-lived link to the original, for checking a transcription."""
    doc = await _owned(session, document_id, user_id)
    if not doc.storage_key:
        raise HTTPException(
            status.HTTP_409_CONFLICT,
            "This document predates keeping originals, so there is nothing to show.",
        )
    try:
        url = await get_store(settings).presigned_get(doc.storage_key)
    except StorageError as exc:
        raise HTTPException(status.HTTP_503_SERVICE_UNAVAILABLE, "Storage is unavailable.") from exc
    return {"url": url, "filename": doc.filename}


@router.get("/{document_id}/job", response_model=JobOut)
async def latest_job(document_id: str, user_id: UserId, session: Db) -> JobOut:
    """How far ingestion got, so a stuck upload is diagnosable from the app."""
    await _owned(session, document_id, user_id)
    job = (
        await session.scalars(
            select(IngestionJob)
            .where(IngestionJob.document_id == document_id)
            .order_by(IngestionJob.created_at.desc())
            .limit(1)
        )
    ).first()
    if job is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No ingestion job for this document.")
    return JobOut(
        id=job.id,
        document_id=job.document_id,
        stage=job.stage,
        status=job.status,
        attempts=job.attempts,
        pages_done=job.pages_done,
        pages_total=job.pages_total,
        error=job.error,
    )


@router.delete("/{document_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_document(document_id: str, user_id: UserId, session: Db, settings: Config) -> None:
    """Delete a document and everything derived from it.

    The cascade is the whole point. A document that is "deleted" but whose text
    still answers questions, or whose original is still sitting in a bucket, is
    a privacy bug rather than untidiness.
    """
    doc = await _owned(session, document_id, user_id)
    key = doc.storage_key

    question_ids = list(
        (await session.scalars(select(Question.id).where(Question.document_id == doc.id))).all()
    )
    if question_ids:
        await session.execute(delete(Attempt).where(Attempt.question_id.in_(question_ids)))
        await session.execute(delete(ReviewState).where(ReviewState.question_id.in_(question_ids)))
        await session.execute(delete(Question).where(Question.id.in_(question_ids)))
    await session.execute(delete(DocumentChunk).where(DocumentChunk.document_id == doc.id))
    await session.execute(delete(DocumentPage).where(DocumentPage.document_id == doc.id))
    await session.execute(delete(IngestionJob).where(IngestionJob.document_id == doc.id))
    await session.delete(doc)
    await session.commit()

    # Last, and outside the transaction: the database is the record of what
    # exists, and an orphaned object is recoverable while a deleted one is not.
    if key:
        await get_store(settings).delete(key)


class ReindexResult(BaseModel):
    documents: int
    chunks: int
    skipped: int


@router.post("/reindex", response_model=ReindexResult)
async def reindex(
    user_id: UserId, session: Db, settings: Config, force: bool = False
) -> ReindexResult:
    """Build chunks for documents that have none.

    Needed after enabling real embeddings, after correcting pages, and after any
    future change of embedding model — which is a batch job with an A/B, never
    an in-place rewrite that mixes two vector spaces. ``force`` rebuilds
    everything rather than only what is missing.
    """
    from app.memory.embeddings import get_embedder, is_stub
    from app.retrieval.corpus import index_document

    embedder = get_embedder(settings)
    if is_stub(embedder):
        raise HTTPException(
            status.HTTP_503_SERVICE_UNAVAILABLE,
            "Embeddings are the development stub; indexing would produce meaningless vectors.",
        )

    documents = list(
        (
            await session.scalars(
                select(Document).where(
                    Document.user_id == user_id,
                    Document.deleted_at.is_(None),
                    Document.ocr_status == "done",
                )
            )
        ).all()
    )

    indexed = chunks = skipped = 0
    for document in documents:
        if not force:
            existing = (
                await session.execute(
                    select(DocumentChunk.id)
                    .where(DocumentChunk.document_id == document.id)
                    .limit(1)
                )
            ).first()
            if existing is not None:
                skipped += 1
                continue
        try:
            count = await index_document(session, document, embedder=embedder)
        except Exception as exc:
            # One unreadable document must not stop the rest being indexed.
            logger.warning("reindex failed for %s: %s", document.id, exc)
            skipped += 1
            continue
        if count:
            indexed += 1
            chunks += count
        else:
            skipped += 1
        await session.commit()

    return ReindexResult(documents=indexed, chunks=chunks, skipped=skipped)
