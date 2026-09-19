"""Authenticated document ingestion endpoints.

Upload returns immediately with a document id; the OCR ladder runs in a
background task so a request is never blocked on model calls. Re-uploading
identical bytes is a no-op that returns the existing document.
"""

from __future__ import annotations

import logging

from fastapi import (
    APIRouter,
    BackgroundTasks,
    Depends,
    File,
    Form,
    HTTPException,
    UploadFile,
    status,
)
from sqlalchemy import Integer, func, select, update
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import build_brain
from app.config import Settings, get_settings
from app.db import SessionLocal, get_session
from app.ingest.classify import classify_document
from app.ingest.pipeline import find_duplicate, process_document, sha256_hex
from app.ingest.questions import is_paper, read_past_paper
from app.ingest.schemas import (
    DocumentListItem,
    DocumentStatusResponse,
    DocumentUpdate,
    IngestResponse,
    QuestionSummary,
)
from app.memory.embeddings import get_embedder
from app.models import Course, Document, DocumentPage, IngestionJob, PastPaperQuestion, Question
from app.retrieval.corpus import index_document
from app.retrieval.scope import CorpusScope, document_filter
from app.storage import StorageError, get_store, object_key

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/documents", tags=["documents"])

# Bound an upload so a runaway request can't exhaust memory (files are held in
# memory for the background worker). Generous for exam papers and lecture notes.
_MAX_UPLOAD_BYTES = 40 * 1024 * 1024


async def _process_in_background(
    doc_id: str, data: bytes | None, settings: Settings, job_id: str | None = None
) -> None:
    """Own session, own brain, own errors — never surfaces to the request.

    ``data`` may be None on a retry: the original is in object storage, so a
    re-run does not depend on the caller still holding the bytes.
    """
    try:
        async with SessionLocal() as session:
            doc = await session.get(Document, doc_id)
            if doc is None:
                return
            job = await session.get(IngestionJob, job_id) if job_id else None
            if data is None:
                if not doc.storage_key:
                    logger.warning("cannot reprocess %s: no stored original", doc_id)
                    return
                data = await get_store(settings).get(doc.storage_key)
            brain = await build_brain(session, settings)
            await process_document(session, doc, data, brain=brain, settings=settings, job=job)
            if doc.ocr_status == "done":
                try:
                    await classify_document(session, doc, brain=brain)
                    await session.commit()
                except Exception as exc:  # classification is best-effort
                    logger.warning("document classification failed for %s: %s", doc_id, exc)
                try:
                    # Make the document answerable. Failing here leaves
                    # readable pages behind, so it is recorded and retried
                    # rather than losing the whole ingest.
                    count = await index_document(session, doc, embedder=get_embedder(settings))
                    if job is not None:
                        job.stage = "indexed"
                    await session.commit()
                    logger.info("indexed %d chunk(s) for %s", count, doc_id)
                except Exception as exc:
                    logger.warning("chunk indexing failed for %s: %s", doc_id, exc)
                    if job is not None:
                        job.stage = "pages"
                        job.error = f"indexing failed: {exc}"[:2000]
                        await session.commit()
                if is_paper(doc):
                    # A paper is read for its questions without being asked.
                    # Best-effort: the pages and the index are already safe.
                    try:
                        await read_past_paper(session, doc, brain=brain, job=job)
                    except Exception as exc:
                        logger.warning("question reading failed for %s: %s", doc_id, exc)
    except Exception as exc:  # a background failure must never crash the worker
        logger.warning("document ingest task failed for %s: %s", doc_id, exc)


@router.post("/ingest", response_model=IngestResponse, status_code=status.HTTP_202_ACCEPTED)
async def ingest_document(
    background_tasks: BackgroundTasks,
    file: UploadFile = File(...),
    doc_type: str = Form("other"),
    course_id: str | None = Form(None),
    year: int | None = Form(None),
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> IngestResponse:
    data = await file.read(_MAX_UPLOAD_BYTES + 1)
    if not data:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Empty upload.")
    if len(data) > _MAX_UPLOAD_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            detail=f"File exceeds the {_MAX_UPLOAD_BYTES // (1024 * 1024)} MB limit.",
        )

    linked_course_id: str | None = None
    if course_id is not None:
        course = await session.get(Course, course_id)
        if course is None or course.user_id != user_id:
            raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Course not found.")
        linked_course_id = course.id

    sha256 = sha256_hex(data)
    existing = await find_duplicate(session, user_id=user_id, sha256=sha256)
    if existing is not None:
        relinked = linked_course_id is not None and existing.course_id != linked_course_id
        if relinked:
            existing.course_id = linked_course_id
            await session.execute(
                update(Question)
                .where(Question.document_id == existing.id)
                .values(course_id=linked_course_id)
            )
        # A fresh upload explicitly retries failed or unreadable OCR using its bytes.
        readable = await session.scalar(
            select(DocumentPage.id)
            .where(DocumentPage.document_id == existing.id, DocumentPage.text != "")
            .limit(1)
        )
        retry_ocr = existing.ocr_status == "error" or (
            existing.ocr_status == "done" and readable is None
        )
        if retry_ocr:
            existing.ocr_status = "pending"
            existing.error = None
        if relinked or retry_ocr:
            await session.commit()
        if retry_ocr:
            retry = IngestionJob(
                user_id=user_id, document_id=existing.id, stage="queued", status="queued"
            )
            session.add(retry)
            await session.commit()
            background_tasks.add_task(_process_in_background, existing.id, data, settings, retry.id)
        return IngestResponse(
            document_id=existing.id,
            status=existing.ocr_status,
            sha256=sha256,
            duplicate=True,
        )

    doc = Document(
        user_id=user_id,
        course_id=linked_course_id,
        doc_type=doc_type,
        filename=file.filename or "upload",
        content_type=file.content_type,
        sha256=sha256,
        size_bytes=len(data),
        year=year,
        ocr_status="pending",
    )
    session.add(doc)
    await session.flush()

    # Keep the original before any text is extracted from it. If storage is
    # down, refuse the upload rather than accepting a document whose source is
    # already lost — a transcription with no page behind it cannot be checked.
    store = get_store(settings)
    key = object_key(user_id, doc.id, content_type=file.content_type, filename=doc.filename)
    try:
        await store.ensure_bucket()
        await store.put(key, data, content_type=file.content_type)
    except StorageError as exc:
        await session.rollback()
        logger.warning("upload rejected, storage unavailable: %s", exc)
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Storage is unavailable, so the upload was not accepted. Try again shortly.",
        ) from exc
    doc.storage_key = key

    job = IngestionJob(user_id=user_id, document_id=doc.id, stage="queued", status="queued")
    session.add(job)
    await session.commit()

    background_tasks.add_task(_process_in_background, doc.id, data, settings, job.id)
    return IngestResponse(document_id=doc.id, status=doc.ocr_status, sha256=sha256)


@router.get("", response_model=list[DocumentListItem])
async def list_documents(
    course_id: str | None = None,
    scope: CorpusScope = CorpusScope.PRODUCTION,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[DocumentListItem]:
    # Synthetic fixtures are absent from the library unless asked for by name:
    # they look exactly like real papers on a list, which is how someone ends
    # up revising from one.
    stmt = select(Document).where(Document.user_id == user_id, document_filter(scope))
    if course_id is not None:
        # Scope to one unit's materials (the in-unit Study view).
        stmt = stmt.where(Document.course_id == course_id)
    stmt = stmt.order_by(Document.created_at.desc()).limit(200)
    rows = (await session.execute(stmt)).scalars().all()
    read = await _questions_read(session, [d.id for d in rows])
    return [
        DocumentListItem(
            id=d.id,
            filename=d.filename,
            doc_type=d.doc_type,
            course_id=d.course_id,
            ocr_status=d.ocr_status,
            page_count=d.page_count,
            created_at=d.created_at,
            questions=read.get(d.id),
        )
        for d in rows
    ]


async def _questions_read(
    session: AsyncSession, document_ids: list[str]
) -> dict[str, QuestionSummary]:
    """What was read from each paper: rows, rows to check, rows a human confirmed.

    Absent from the result means nothing was read — a paper that is still
    processing, or a document that is not a paper.
    """
    if not document_ids:
        return {}
    rows = (
        await session.execute(
            select(
                PastPaperQuestion.document_id,
                func.count(),
                func.sum(func.cast(PastPaperQuestion.needs_review, Integer)),
                func.sum(func.cast(PastPaperQuestion.verified_by_user, Integer)),
            )
            .where(
                PastPaperQuestion.document_id.in_(document_ids),
                PastPaperQuestion.deleted_at.is_(None),
            )
            .group_by(PastPaperQuestion.document_id)
        )
    ).all()
    return {
        document_id: QuestionSummary(
            rows=int(total), needs_review=int(review or 0), verified=int(verified or 0)
        )
        for document_id, total, review, verified in rows
    }


@router.get("/{document_id}", response_model=DocumentStatusResponse)
async def get_document_status(
    document_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> DocumentStatusResponse:
    doc = await session.get(Document, document_id)
    if doc is None or doc.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Document not found.")

    engine_rows = (
        await session.execute(
            select(DocumentPage.ocr_engine, func.count())
            .where(DocumentPage.document_id == document_id)
            .group_by(DocumentPage.ocr_engine)
        )
    ).all()
    engines = {engine: count for engine, count in engine_rows}

    return DocumentStatusResponse(
        id=doc.id,
        filename=doc.filename,
        doc_type=doc.doc_type,
        course_id=doc.course_id,
        year=doc.year,
        ocr_status=doc.ocr_status,
        ocr_engine=doc.ocr_engine,
        page_count=doc.page_count,
        error=doc.error,
        created_at=doc.created_at,
        engines=engines,
        questions=(await _questions_read(session, [doc.id])).get(doc.id),
    )


@router.patch("/{document_id}", response_model=DocumentListItem)
async def update_document(
    document_id: str,
    body: DocumentUpdate,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> DocumentListItem:
    """Correct a document's unit link and/or type (the manual path for §8 when
    auto-classification couldn't tell). Questions from this document are re-linked
    to match, so unit counts stay correct."""
    doc = await session.get(Document, document_id)
    if doc is None or doc.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Document not found.")

    if body.course_id is not None:
        if body.course_id.strip() == "":
            doc.course_id = None
        else:
            course = await session.get(Course, body.course_id)
            if course is None or course.user_id != user_id:
                raise HTTPException(
                    status_code=status.HTTP_404_NOT_FOUND, detail="Course not found."
                )
            doc.course_id = course.id
        await session.execute(
            update(Question).where(Question.document_id == doc.id).values(course_id=doc.course_id)
        )
    if body.doc_type is not None:
        doc.doc_type = body.doc_type.strip() or "other"
    await session.commit()
    return DocumentListItem(
        id=doc.id,
        filename=doc.filename,
        doc_type=doc.doc_type,
        course_id=doc.course_id,
        ocr_status=doc.ocr_status,
        page_count=doc.page_count,
        created_at=doc.created_at,
    )
