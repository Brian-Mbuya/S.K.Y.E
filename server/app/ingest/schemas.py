"""Pydantic schemas for the ingestion pipeline and its endpoints."""

from __future__ import annotations

from datetime import datetime

from pydantic import BaseModel, Field


class OcrResult(BaseModel):
    """Structured output of a single multimodal OCR call over one page image."""

    text: str = Field(description="All text read from the page, in reading order.")
    visual_description: str = Field(
        default="",
        description="Visible objects, charts and spatial relationships; no guesses.",
    )
    confidence: float = Field(
        ge=0.0, le=1.0, description="0..1 self-estimate of transcription quality."
    )


class IngestResponse(BaseModel):
    """Returned by POST /documents/ingest. Processing continues in the background."""

    document_id: str
    status: str
    sha256: str
    # True when identical bytes were already ingested for this user (a no-op re-upload).
    duplicate: bool = False


class QuestionSummary(BaseModel):
    """What was read from a paper. ``needs_review`` is the count a human should
    look at — rows without a printed mark, or in a question whose parts did not
    add up to its total."""

    rows: int
    needs_review: int
    verified: int


class DocumentStatusResponse(BaseModel):
    """Returned by GET /documents/{id} — the OCR state and per-engine page tallies."""

    id: str
    filename: str
    doc_type: str
    course_id: str | None = None
    year: int | None = None
    ocr_status: str
    ocr_engine: str | None = None
    page_count: int
    error: str | None = None
    created_at: datetime
    # Count of pages read by each engine: native / gemini / skipped / error.
    engines: dict[str, int] = Field(default_factory=dict)
    # None until the paper has been read for its questions (or if it is not one).
    questions: QuestionSummary | None = None


class DocumentListItem(BaseModel):
    """A row in the user's document list."""

    id: str
    filename: str
    doc_type: str
    course_id: str | None = None
    ocr_status: str
    page_count: int
    created_at: datetime
    questions: QuestionSummary | None = None


class DocumentUpdate(BaseModel):
    """Manual correction of a document's classification / unit link. An empty
    string for course_id unlinks it."""

    course_id: str | None = None
    doc_type: str | None = None
