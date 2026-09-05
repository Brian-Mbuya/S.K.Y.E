"""Tests for the document ingestion OCR ladder.

The native path uses a real PyMuPDF-generated PDF (no model call). The OCR path
uses a fake brain so no network or API key is needed; it asserts that text-less
pages escalate to the ``multimodal_ocr`` role and that the per-run cost ceiling
caps how many pages may do so.
"""

from __future__ import annotations

from io import BytesIO
from typing import Any

import pymupdf
import pytest
from fastapi import BackgroundTasks, UploadFile
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.ingest.api import ingest_document
from app.ingest.pipeline import find_duplicate, process_document, sha256_hex
from app.ingest.schemas import OcrResult
from app.models import Course, Device, Document, DocumentPage, Question
from app.notifications.fcm import SendResult


class _FakeBrain:
    """Duck-typed BrainProvider: returns fixed OCR output, counts its calls."""

    def __init__(self, text: str = "handwritten answer", confidence: float = 0.9) -> None:
        self.text = text
        self.confidence = confidence
        self.calls = 0

    async def reason(
        self,
        messages: list[dict[str, Any]],
        *,
        response_model: type[Any] | None = None,
        tools: list[dict[str, Any]] | None = None,
        role: str = "default",
    ) -> Any:
        self.calls += 1
        assert role == "multimodal_ocr"
        assert response_model is OcrResult
        return OcrResult(text=self.text, confidence=self.confidence)


class _FakeFCM:
    def __init__(self) -> None:
        self.sent: list[tuple[str, str, dict[str, str]]] = []

    async def send(
        self,
        token: str,
        *,
        title: str,
        body: str,
        data: dict[str, str],
    ) -> SendResult:
        self.sent.append((token, title, data))
        return SendResult(ok=True)


def _pdf(pages: list[str]) -> bytes:
    """A PDF with one page per string; an empty string yields a text-less page."""
    doc = pymupdf.open()
    for content in pages:
        page = doc.new_page()
        if content:
            page.insert_text((72, 100), content, fontsize=14)
    data: bytes = doc.tobytes()
    doc.close()
    return data


async def _new_document(session: AsyncSession, data: bytes) -> Document:
    doc = Document(
        user_id="brian",
        doc_type="past_paper",
        filename="paper.pdf",
        content_type="application/pdf",
        sha256=sha256_hex(data),
    )
    session.add(doc)
    await session.flush()
    return doc


async def _pages(session: AsyncSession, document_id: str) -> list[DocumentPage]:
    rows = (
        (
            await session.execute(
                select(DocumentPage)
                .where(DocumentPage.document_id == document_id)
                .order_by(DocumentPage.page_no)
            )
        )
        .scalars()
        .all()
    )
    return list(rows)


@pytest.mark.asyncio
async def test_native_extraction_makes_no_model_call(db_session: AsyncSession) -> None:
    data = _pdf(["Question 1. Define a binary search tree. (10 marks)"])
    doc = await _new_document(db_session, data)
    brain = _FakeBrain()

    await process_document(db_session, doc, data, brain=brain, settings=get_settings())

    assert brain.calls == 0
    assert doc.ocr_status == "done"
    assert doc.ocr_engine == "native"
    assert doc.page_count == 1
    pages = await _pages(db_session, doc.id)
    assert pages[0].ocr_engine == "native"
    assert pages[0].ocr_confidence == 1.0
    assert "binary search tree" in pages[0].text


@pytest.mark.asyncio
async def test_textless_page_escalates_to_gemini(db_session: AsyncSession) -> None:
    data = _pdf(["Real embedded text on page one, plenty of characters here.", ""])
    doc = await _new_document(db_session, data)
    brain = _FakeBrain(text="scanned page two text", confidence=0.82)

    await process_document(db_session, doc, data, brain=brain, settings=get_settings())

    assert brain.calls == 1  # only the text-less page was OCR'd
    assert doc.ocr_status == "done"
    assert doc.ocr_engine == "mixed"
    pages = await _pages(db_session, doc.id)
    assert pages[0].ocr_engine == "native"
    assert pages[1].ocr_engine == "gemini"
    assert pages[1].text == "scanned page two text"
    assert pages[1].ocr_confidence == pytest.approx(0.82)


@pytest.mark.asyncio
async def test_cost_guard_caps_gemini_pages(db_session: AsyncSession) -> None:
    data = _pdf(["", "", ""])  # three text-less pages
    doc = await _new_document(db_session, data)
    brain = _FakeBrain()
    settings = get_settings().model_copy(update={"ingest_gemini_page_ceiling": 1})

    await process_document(db_session, doc, data, brain=brain, settings=settings)

    assert brain.calls == 1  # ceiling honoured, not three calls
    pages = await _pages(db_session, doc.id)
    assert pages[0].ocr_engine == "gemini"
    assert pages[1].ocr_engine == "skipped"
    assert pages[2].ocr_engine == "skipped"


@pytest.mark.asyncio
async def test_reprocess_replaces_pages(db_session: AsyncSession) -> None:
    data = _pdf(["Some genuine text content for a native page here."])
    doc = await _new_document(db_session, data)
    brain = _FakeBrain()

    await process_document(db_session, doc, data, brain=brain, settings=get_settings())
    await process_document(db_session, doc, data, brain=brain, settings=get_settings())

    pages = await _pages(db_session, doc.id)
    assert len(pages) == 1  # not duplicated on re-run


@pytest.mark.asyncio
async def test_unreadable_bytes_mark_error(db_session: AsyncSession) -> None:
    data = b"this is definitely not a pdf"
    doc = await _new_document(db_session, data)
    brain = _FakeBrain()

    await process_document(db_session, doc, data, brain=brain, settings=get_settings())

    assert doc.ocr_status == "error"
    assert doc.error


@pytest.mark.asyncio
async def test_find_duplicate_matches_bytes(db_session: AsyncSession) -> None:
    data = _pdf(["Whatever content, we only care about the digest here."])
    doc = await _new_document(db_session, data)
    await db_session.commit()

    hit = await find_duplicate(db_session, user_id="brian", sha256=sha256_hex(data))
    assert hit is not None and hit.id == doc.id
    miss = await find_duplicate(db_session, user_id="brian", sha256="0" * 64)
    assert miss is None


@pytest.mark.asyncio
async def test_duplicate_upload_with_course_relinks_document_and_questions(
    db_session: AsyncSession,
) -> None:
    data = _pdf(["Question 1. Define a binary search tree. (10 marks)"])
    doc = await _new_document(db_session, data)
    question = Question(
        user_id="brian",
        document_id=doc.id,
        text="Define a binary search tree.",
        verified_by_user=False,
    )
    course = Course(
        user_id="brian",
        code="COSC 428",
        title="Operating Systems",
        semester="SEM1",
    )
    db_session.add_all([question, course])
    await db_session.commit()

    response = await ingest_document(
        BackgroundTasks(),
        UploadFile(file=BytesIO(data), filename="paper.pdf"),
        doc_type="other",
        course_id=course.id,
        year=None,
        user_id="brian",
        settings=get_settings(),
        session=db_session,
    )

    await db_session.refresh(question)
    assert response.duplicate is True
    assert doc.course_id == course.id
    assert question.course_id == course.id


@pytest.mark.asyncio
async def test_completion_notifies_active_device_without_document_metadata(
    db_session: AsyncSession,
) -> None:
    data = _pdf(["A complete native-text exam page with enough content."])
    doc = await _new_document(db_session, data)
    db_session.add(Device(user_id="brian", fcm_token="phone-token", active=True))
    await db_session.flush()
    fcm = _FakeFCM()

    await process_document(
        db_session,
        doc,
        data,
        brain=_FakeBrain(),
        settings=get_settings(),
        fcm=fcm,
    )

    assert fcm.sent == [("phone-token", "Upload ready", {"type": "document_ingest_complete"})]


def test_ingest_requires_auth(client: Any) -> None:
    files = {"file": ("x.pdf", b"%PDF-1.4", "application/pdf")}
    resp = client.post("/documents/ingest", files=files)
    assert resp.status_code == 401
