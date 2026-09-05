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
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.brain.model_config import build_brain
from app.config import Settings, get_settings
from app.db import SessionLocal, get_session
from app.ingest.pipeline import find_duplicate, process_document, sha256_hex
from app.ingest.schemas import DocumentListItem, DocumentStatusResponse, IngestResponse
from app.models import Document, DocumentPage

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/documents", tags=["documents"])

# Bound an upload so a runaway request can't exhaust memory (files are held in
# memory for the background worker). Generous for exam papers and lecture notes.
_MAX_UPLOAD_BYTES = 40 * 1024 * 1024


async def _process_in_background(doc_id: str, data: bytes, settings: Settings) -> None:
    """Own session, own brain, own errors — never surfaces to the request."""
    try:
        async with SessionLocal() as session:
            doc = await session.get(Document, doc_id)
            if doc is None:
                return
            brain = await build_brain(session, settings)
            await process_document(session, doc, data, brain=brain, settings=settings)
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

    sha256 = sha256_hex(data)
    existing = await find_duplicate(session, user_id=user_id, sha256=sha256)
    if existing is not None:
        # A fresh upload explicitly retries failed or unreadable OCR using its bytes.
        readable = await session.scalar(
            select(DocumentPage.id)
            .where(DocumentPage.document_id == existing.id, DocumentPage.text != "")
            .limit(1)
        )
        if existing.ocr_status == "error" or (existing.ocr_status == "done" and readable is None):
            existing.ocr_status = "pending"
            existing.error = None
            await session.commit()
            background_tasks.add_task(_process_in_background, existing.id, data, settings)
        return IngestResponse(
            document_id=existing.id,
            status=existing.ocr_status,
            sha256=sha256,
            duplicate=True,
        )

    doc = Document(
        user_id=user_id,
        course_id=course_id,
        doc_type=doc_type,
        filename=file.filename or "upload",
        content_type=file.content_type,
        sha256=sha256,
        year=year,
        ocr_status="pending",
    )
    session.add(doc)
    await session.commit()

    background_tasks.add_task(_process_in_background, doc.id, data, settings)
    return IngestResponse(document_id=doc.id, status=doc.ocr_status, sha256=sha256)


@router.get("", response_model=list[DocumentListItem])
async def list_documents(
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[DocumentListItem]:
    rows = (
        (
            await session.execute(
                select(Document)
                .where(Document.user_id == user_id)
                .order_by(Document.created_at.desc())
                .limit(200)
            )
        )
        .scalars()
        .all()
    )
    return [
        DocumentListItem(
            id=d.id,
            filename=d.filename,
            doc_type=d.doc_type,
            ocr_status=d.ocr_status,
            page_count=d.page_count,
            created_at=d.created_at,
        )
        for d in rows
    ]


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
    )
