"""SQLAlchemy models.

The embedding column is ``Vector(768)`` on PostgreSQL and a JSON variant
elsewhere, so the hermetic SQLite test suite can create every table. The
``tsv`` generated column and the HNSW index are PostgreSQL-only and live in the
migration, not the ORM (they are queried in M7).
"""

import uuid
from datetime import date, datetime, time
from typing import Any

from pgvector.sqlalchemy import Vector
from sqlalchemy import (
    JSON,
    Boolean,
    CheckConstraint,
    Date,
    DateTime,
    Float,
    ForeignKey,
    Index,
    Integer,
    SmallInteger,
    String,
    Text,
    Time,
    UniqueConstraint,
    func,
    text,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.db import Base

# One shared embedding type: pgvector on Postgres, JSON everywhere else.
_EMBEDDING = Vector(768).with_variant(JSON(), "sqlite")


def _uuid() -> str:
    return uuid.uuid4().hex


class Model(Base):
    """LLM model config, looked up by role. Model strings live here, never in code."""

    __tablename__ = "models"

    role: Mapped[str] = mapped_column(String(64), primary_key=True)
    model_string: Mapped[str] = mapped_column(String(255))
    params: Mapped[dict[str, Any]] = mapped_column(JSON, default=dict)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class Note(Base):
    __tablename__ = "notes"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    title: Mapped[str] = mapped_column(String(500))
    body: Mapped[str] = mapped_column(Text)
    embedding: Mapped[list[float] | None] = mapped_column(_EMBEDDING, nullable=True)
    embedding_model: Mapped[str | None] = mapped_column(String(128), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class ToolExecution(Base):
    """One row per policy decision (allow / deny / confirm). The audit trail."""

    __tablename__ = "tool_executions"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    tool: Mapped[str] = mapped_column(String(255))
    args: Mapped[dict[str, Any]] = mapped_column(JSON)
    tier: Mapped[str] = mapped_column(String(32))
    decision: Mapped[str] = mapped_column(String(32))
    trust_context: Mapped[str] = mapped_column(String(32))
    status: Mapped[str] = mapped_column(String(32))
    latency_ms: Mapped[int] = mapped_column(Integer, default=0)
    correlation_id: Mapped[str] = mapped_column(String(36))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class PendingAction(Base):
    """A SENSITIVE action awaiting the user's explicit approval (executed in M4c)."""

    __tablename__ = "pending_actions"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    tool: Mapped[str] = mapped_column(String(255))
    args: Mapped[dict[str, Any]] = mapped_column(JSON)
    summary: Mapped[str] = mapped_column(Text)
    status: Mapped[str] = mapped_column(String(32), default="pending")
    expires_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Profile(Base):
    __tablename__ = "profiles"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), unique=True, index=True)
    display_name: Mapped[str | None] = mapped_column(String(255), nullable=True)
    tz: Mapped[str] = mapped_column(String(64), default="Africa/Nairobi")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Preference(Base):
    __tablename__ = "preferences"
    __table_args__ = (UniqueConstraint("user_id", "key", name="uq_preferences_user_key"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    key: Mapped[str] = mapped_column(String(255))
    value: Mapped[Any] = mapped_column(JSON)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class Conversation(Base):
    __tablename__ = "conversations"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    title: Mapped[str | None] = mapped_column(String(500), nullable=True)
    started_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    updated_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    archived_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class Message(Base):
    __tablename__ = "messages"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    conversation_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("conversations.id"), index=True
    )
    role: Mapped[str] = mapped_column(String(32))
    content: Mapped[str] = mapped_column(Text)
    trust_context: Mapped[str] = mapped_column(String(32), default="trusted")
    # A user turn is persisted before the model runs, so a provider failure
    # never loses what was typed. "pending" until the assistant reply lands.
    status: Mapped[str] = mapped_column(String(16), default="complete")
    error: Mapped[str | None] = mapped_column(Text, nullable=True)
    request_id: Mapped[str | None] = mapped_column(String(32), nullable=True, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class ConversationWorkingMemory(Base):
    """What this conversation is currently doing, stored structurally.

    Deliberately not an LLM summary. "next: a166-a168" is state, and state that
    matters must survive a restart verbatim rather than being paraphrased by a
    model that might drop it.
    """

    __tablename__ = "conversation_working_memory"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    conversation_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("conversations.id", ondelete="CASCADE"), unique=True
    )
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    current_objective: Mapped[str | None] = mapped_column(Text, nullable=True)
    active_workflow: Mapped[str | None] = mapped_column(String(200), nullable=True)
    current_step: Mapped[str | None] = mapped_column(String(500), nullable=True)
    last_completed_step: Mapped[str | None] = mapped_column(String(500), nullable=True)
    next_expected_step: Mapped[str | None] = mapped_column(String(500), nullable=True)
    entities: Mapped[Any] = mapped_column(JSON, default=dict)
    constraints: Mapped[Any] = mapped_column(JSON, default=list)
    referenced_documents: Mapped[Any] = mapped_column(JSON, default=list)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class ConversationSummary(Base):
    """A compact account of everything older than the raw message window."""

    __tablename__ = "conversation_summary"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    conversation_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("conversations.id", ondelete="CASCADE"), unique=True
    )
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    summary: Mapped[str] = mapped_column(Text, default="")
    covered_through_message_id: Mapped[str | None] = mapped_column(String(36), nullable=True)
    message_count: Mapped[int] = mapped_column(Integer, default=0)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class Memory(Base):
    """A durable fact about the user. History is invalidated, never destroyed:
    a superseded row keeps its content and gets ``valid_to`` set."""

    __tablename__ = "memories"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    content: Mapped[str] = mapped_column(Text)
    kind: Mapped[str] = mapped_column(String(64), default="fact")
    importance: Mapped[int] = mapped_column(SmallInteger, default=5)
    embedding: Mapped[list[float] | None] = mapped_column(_EMBEDDING, nullable=True)
    embedding_model: Mapped[str | None] = mapped_column(String(128), nullable=True)
    source_message_id: Mapped[str | None] = mapped_column(String(36), nullable=True)
    valid_from: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    valid_to: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    last_accessed_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Task(Base):
    __tablename__ = "tasks"
    __table_args__ = (UniqueConstraint("user_id", "client_event_id", name="uq_tasks_client_event"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    title: Mapped[str] = mapped_column(String(500))
    detail: Mapped[str | None] = mapped_column(Text, nullable=True)
    due_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    status: Mapped[str] = mapped_column(String(32), default="pending")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    # The phone's outbox event id: a retried create is the same task (2026-10-27).
    client_event_id: Mapped[str | None] = mapped_column(String(80), nullable=True)


class Reminder(Base):
    """A scheduled reminder. ``next_fire_at`` (UTC) is the source of truth; the
    scheduler scans for due rows. ``rrule`` is RFC 5545 (null = one-off)."""

    __tablename__ = "reminders"
    __table_args__ = (
        UniqueConstraint("user_id", "client_event_id", name="uq_reminders_client_event"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # Set when the phone created it (N6): a retry of the same capture is the
    # same reminder, not a second one. Null for rows Jarvis made himself.
    client_event_id: Mapped[str | None] = mapped_column(String(80), nullable=True)
    text: Mapped[str] = mapped_column(Text)
    rrule: Mapped[str | None] = mapped_column(String(500), nullable=True)
    tz: Mapped[str] = mapped_column(String(64), default="Africa/Nairobi")
    dtstart: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    next_fire_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    active: Mapped[bool] = mapped_column(Boolean, default=True, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class ReminderFire(Base):
    """One row per (reminder, occurrence). The unique constraint makes a
    double-fire a no-op by construction."""

    __tablename__ = "reminder_fires"
    __table_args__ = (
        UniqueConstraint("reminder_id", "occurrence_utc", name="uq_reminder_fires_occurrence"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    reminder_id: Mapped[str] = mapped_column(String(36), ForeignKey("reminders.id"), index=True)
    occurrence_utc: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    fired_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Device(Base):
    __tablename__ = "devices"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    fcm_token: Mapped[str] = mapped_column(String(512), unique=True)
    platform: Mapped[str] = mapped_column(String(32), default="android")
    active: Mapped[bool] = mapped_column(Boolean, default=True)
    last_seen_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Course(Base):
    """A course owned by the single Jarvis user."""

    __tablename__ = "courses"
    # Partial unique index, not a plain constraint: a soft-deleted unit must not
    # keep holding its code hostage. Deleting COSC 473 and adding it back is an
    # ordinary thing to do, and it has to work.
    __table_args__ = (
        Index(
            "uq_courses_user_code_semester",
            "user_id",
            "code",
            "semester",
            unique=True,
            postgresql_where=text("deleted_at IS NULL"),
            sqlite_where=text("deleted_at IS NULL"),
        ),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    code: Mapped[str] = mapped_column(String(64))
    title: Mapped[str] = mapped_column(String(500))
    semester: Mapped[str] = mapped_column(String(128))
    credit_hours: Mapped[float | None] = mapped_column(Float, nullable=True)
    lecturer: Mapped[str | None] = mapped_column(String(255), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class TimetableEvent(Base):
    """A weekly class meeting. Monday is weekday 0; Sunday is 6."""

    __tablename__ = "timetable_events"
    __table_args__ = (
        CheckConstraint("weekday >= 0 AND weekday <= 6", name="ck_timetable_weekday"),
        CheckConstraint("end_time > start_time", name="ck_timetable_time_order"),
        UniqueConstraint("user_id", "client_event_id", name="uq_timetable_user_client_event"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    course_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("courses.id", ondelete="CASCADE"), index=True
    )
    weekday: Mapped[int] = mapped_column(SmallInteger)
    start_time: Mapped[time] = mapped_column(Time)
    end_time: Mapped[time] = mapped_column(Time)
    venue: Mapped[str | None] = mapped_column(String(255), nullable=True)
    tz: Mapped[str] = mapped_column(String(64), default="Africa/Nairobi")
    client_event_id: Mapped[str | None] = mapped_column(String(160), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class Semester(Base):
    """A named academic period. Exactly one is current at a time.

    ``Course.semester`` keeps the label as a string, so this table adds dates
    and a current-flag without forcing a foreign key onto every course.
    """

    __tablename__ = "semesters"
    __table_args__ = (UniqueConstraint("user_id", "label", name="uq_semesters_user_label"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    label: Mapped[str] = mapped_column(String(128))
    starts_on: Mapped[date | None] = mapped_column(Date, nullable=True)
    ends_on: Mapped[date | None] = mapped_column(Date, nullable=True)
    is_current: Mapped[bool] = mapped_column(Boolean, default=False)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class Assessment(Base):
    """A course assessment, scored or still upcoming.

    ``weight`` is nullable: a deadline is worth recording before anyone knows
    what percentage it carries.
    """

    __tablename__ = "assessments"
    __table_args__ = (
        CheckConstraint(
            "weight IS NULL OR (weight > 0 AND weight <= 100)", name="ck_assessment_weight"
        ),
        CheckConstraint("max_score IS NULL OR max_score > 0", name="ck_assessment_max_score"),
        CheckConstraint("earned IS NULL OR earned >= 0", name="ck_assessment_earned"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    course_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("courses.id", ondelete="CASCADE"), index=True
    )
    kind: Mapped[str] = mapped_column(String(128))
    title: Mapped[str | None] = mapped_column(String(500), nullable=True)
    weight: Mapped[float | None] = mapped_column(Float, nullable=True)
    assessment_date: Mapped[date] = mapped_column(Date, index=True)
    due_time: Mapped[time | None] = mapped_column(Time, nullable=True)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    earned: Mapped[float | None] = mapped_column(Float, nullable=True)
    max_score: Mapped[float | None] = mapped_column(Float, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class Topic(Base):
    """A course topic; parent_id supports a shallow topic hierarchy."""

    __tablename__ = "topics"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    course_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("courses.id", ondelete="CASCADE"), index=True
    )
    parent_id: Mapped[str | None] = mapped_column(
        String(36), ForeignKey("topics.id", ondelete="CASCADE"), nullable=True
    )
    name: Mapped[str] = mapped_column(String(255))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Document(Base):
    """An uploaded source document (past paper, notes, scan) and its OCR status.

    ``sha256`` is unique per user so re-uploading identical bytes is a no-op.
    ``ocr_engine`` summarises how the pages were read: ``native`` when every
    page had embedded text, ``gemini`` when every read page was OCR'd, or
    ``mixed`` when both were used. Per-page detail lives in ``DocumentPage``.
    """

    __tablename__ = "documents"
    __table_args__ = (UniqueConstraint("user_id", "sha256", name="uq_documents_user_sha256"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    course_id: Mapped[str | None] = mapped_column(
        String(36), ForeignKey("courses.id", ondelete="SET NULL"), nullable=True, index=True
    )
    doc_type: Mapped[str] = mapped_column(String(64), default="other")
    filename: Mapped[str] = mapped_column(String(500))
    content_type: Mapped[str | None] = mapped_column(String(160), nullable=True)
    sha256: Mapped[str] = mapped_column(String(64))
    year: Mapped[int | None] = mapped_column(Integer, nullable=True)
    ocr_status: Mapped[str] = mapped_column(String(32), default="pending", index=True)
    ocr_engine: Mapped[str | None] = mapped_column(String(32), nullable=True)
    page_count: Mapped[int] = mapped_column(Integer, default=0)
    # Documents that say substantially the same thing share a group. Two scans
    # of one exam paper are not the same file — different bytes, different
    # hash — but answering "which paper says this" from either is equally
    # correct, and filling a result page with both tells the reader nothing.
    #
    # Both originals are kept, separately inspectable, with their own
    # provenance. The group only changes how they are ranked and counted.
    duplicate_group_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    # The first document admitted to the group: the one to prefer when a single
    # representative is needed.
    canonical_document_id: Mapped[str | None] = mapped_column(String(36), nullable=True)

    # --- provenance ---------------------------------------------------------
    #
    # Where this document came from and how far it can be trusted. Polished
    # formatting, a real course code and examination-like language are not
    # evidence of authority, so authority is recorded at ingestion rather than
    # inferred later.
    #
    # `synthetic` is the one the query layer enforces on. Test material that
    # reads exactly like a real paper is worse than useless in production: it
    # answers confidently, cites correctly, and is fiction.
    source_kind: Mapped[str] = mapped_column(String(32), default="user_upload", index=True)
    synthetic: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    # "authoritative" (issued by the university), "user" (Brian's own upload of
    # unknown provenance), "non_authoritative" (generated or unverified).
    authority: Mapped[str] = mapped_column(String(32), default="user")
    # Groups a document with the pack it arrived in, so a whole collection can
    # be scoped, re-ingested or retired as one thing.
    collection_id: Mapped[str | None] = mapped_column(String(64), nullable=True, index=True)
    error: Mapped[str | None] = mapped_column(Text, nullable=True)
    # Object-storage key for the original bytes. The original is evidence: a
    # transcription can always be checked against what was actually on the page.
    storage_key: Mapped[str | None] = mapped_column(String(500), nullable=True)
    size_bytes: Mapped[int | None] = mapped_column(Integer, nullable=True)
    needs_review: Mapped[bool] = mapped_column(Boolean, default=False)
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class DocumentPage(Base):
    """One page of a :class:`Document`, with the text read from it and how."""

    __tablename__ = "document_pages"
    __table_args__ = (
        UniqueConstraint("document_id", "page_no", name="uq_document_pages_doc_page"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    document_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("documents.id", ondelete="CASCADE"), index=True
    )
    page_no: Mapped[int] = mapped_column(Integer)
    text: Mapped[str] = mapped_column(Text, default="")
    ocr_engine: Mapped[str] = mapped_column(String(32))
    ocr_confidence: Mapped[float | None] = mapped_column(Float, nullable=True)
    # The machine's attempt, kept when a human corrects the page.
    original_text: Mapped[str | None] = mapped_column(Text, nullable=True)
    needs_review: Mapped[bool] = mapped_column(Boolean, default=False)
    reviewed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Question(Base):
    """An exam question extracted from a Document.

    ``verified_by_user`` is the data-integrity gate (V3): only questions a human
    has confirmed or corrected count toward analytics. Extraction writes rows with
    it False; the correction step flips it True.
    """

    __tablename__ = "questions"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # Nullable: a generated practice question has no single source document.
    document_id: Mapped[str | None] = mapped_column(
        String(36), ForeignKey("documents.id", ondelete="CASCADE"), nullable=True, index=True
    )
    course_id: Mapped[str | None] = mapped_column(
        String(36), ForeignKey("courses.id", ondelete="SET NULL"), nullable=True, index=True
    )
    number: Mapped[str] = mapped_column(String(32), default="")
    text: Mapped[str] = mapped_column(Text)
    marks: Mapped[int | None] = mapped_column(Integer, nullable=True)
    page_no: Mapped[int | None] = mapped_column(Integer, nullable=True)
    topic_id: Mapped[str | None] = mapped_column(
        String(36), ForeignKey("topics.id", ondelete="SET NULL"), nullable=True, index=True
    )
    # generated=True for Jarvis-authored practice questions; False for extracted.
    generated: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    difficulty: Mapped[str | None] = mapped_column(String(16), nullable=True)
    verified_by_user: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Attempt(Base):
    """A self-graded attempt at a :class:`Question`. Analytics aggregate only over
    attempts whose question is ``verified_by_user`` (the V3 data-integrity rule)."""

    __tablename__ = "attempts"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    question_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("questions.id", ondelete="CASCADE"), index=True
    )
    is_correct: Mapped[bool] = mapped_column(Boolean)
    confidence: Mapped[int | None] = mapped_column(SmallInteger, nullable=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )


class ReviewState(Base):
    """FSRS spaced-repetition state for one question (one row per user+question).

    ``card_json`` is the serialised py-fsrs Card (source of truth for scheduling);
    ``due_at`` / ``stability`` / ``difficulty`` are denormalised for querying.
    """

    __tablename__ = "review_states"
    __table_args__ = (
        UniqueConstraint("user_id", "question_id", name="uq_review_states_user_question"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    question_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("questions.id", ondelete="CASCADE"), index=True
    )
    due_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    stability: Mapped[float] = mapped_column(Float, default=0.0)
    difficulty: Mapped[float] = mapped_column(Float, default=0.0)
    reps: Mapped[int] = mapped_column(Integer, default=0)
    card_json: Mapped[str] = mapped_column(Text)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class TopicRating(Base):
    """An Elo-style mastery rating per topic, updated on verified attempts. Only
    surfaced once the user has enough verified attempts (V3 gate, M9)."""

    __tablename__ = "topic_ratings"
    __table_args__ = (UniqueConstraint("user_id", "topic_id", name="uq_topic_ratings_user_topic"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    topic_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("topics.id", ondelete="CASCADE"), index=True
    )
    rating: Mapped[float] = mapped_column(Float, default=1500.0)
    matches: Mapped[int] = mapped_column(Integer, default=0)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class ChangeLog(Base):
    """One reversible change, in the user's language.

    This is what makes Undo possible and what makes a delete safe enough to
    apply immediately: ``inverse`` holds everything needed to put things back.
    """

    __tablename__ = "change_log"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    summary: Mapped[str] = mapped_column(String(500))
    action: Mapped[str] = mapped_column(String(32))
    entity_type: Mapped[str] = mapped_column(String(64))
    entity_id: Mapped[str | None] = mapped_column(String(36), nullable=True)
    inverse: Mapped[Any] = mapped_column(JSON, default=dict)
    source: Mapped[str] = mapped_column(String(32), default="chat")
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )
    undone_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class IngestionJob(Base):
    """One ingestion run, resumable.

    ``stage`` records the last stage that completed, so a retry picks up where
    it stopped rather than paying for every page's OCR again.
    """

    __tablename__ = "ingestion_jobs"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    document_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("documents.id", ondelete="CASCADE"), index=True
    )
    stage: Mapped[str] = mapped_column(String(32), default="queued")
    status: Mapped[str] = mapped_column(String(32), default="queued")
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    pages_done: Mapped[int] = mapped_column(Integer, default=0)
    pages_total: Mapped[int] = mapped_column(Integer, default=0)
    error: Mapped[str | None] = mapped_column(Text, nullable=True)
    started_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    finished_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class DocumentChunk(Base):
    """A retrievable span of a document, anchored to the page it came from.

    ``page_no`` is denormalised alongside ``page_id`` because it is what a
    citation shows the user, and a citation must survive even if the page row
    is later rebuilt by a re-run.
    """

    __tablename__ = "document_chunks"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    document_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("documents.id", ondelete="CASCADE"), index=True
    )
    page_id: Mapped[str | None] = mapped_column(
        String(36), ForeignKey("document_pages.id", ondelete="CASCADE"), nullable=True
    )
    page_no: Mapped[int] = mapped_column(Integer, default=1)
    course_id: Mapped[str | None] = mapped_column(
        String(36), ForeignKey("courses.id", ondelete="SET NULL"), nullable=True, index=True
    )
    doc_type: Mapped[str] = mapped_column(String(64), default="other")
    ordinal: Mapped[int] = mapped_column(Integer, default=0)
    heading: Mapped[str | None] = mapped_column(String(500), nullable=True)
    text: Mapped[str] = mapped_column(Text)
    embedding: Mapped[Any | None] = mapped_column(_EMBEDDING, nullable=True)
    embedding_model: Mapped[str | None] = mapped_column(String(128), nullable=True)
    embedding_version: Mapped[str | None] = mapped_column(String(64), nullable=True)
    embedding_created_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True
    )
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class TopicTaxonomy(Base):
    """A versioned list of the topics a unit actually covers.

    Versioned rather than edited in place because everything downstream — which
    topics carry marks, what to revise, how weak your coverage is — is only
    meaningful relative to the taxonomy it was computed against. Renaming a
    topic under a stored signal would silently rewrite history.

    A taxonomy is `draft` until a human approves it. Extraction may only map
    questions onto an `approved` one: a model that can invent a topic mid-run
    produces analytics nobody can check.
    """

    __tablename__ = "topic_taxonomies"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # A plain reference, not a foreign key. Courses here are soft-deleted, so a
    # database-level CASCADE would only ever fire on a hard delete that must not
    # happen — while making the ORM treat every course deletion as a dependency
    # graph to resolve. The rest of the academic layer references courses the
    # same way.
    course_id: Mapped[str] = mapped_column(String(36), index=True)
    version: Mapped[int] = mapped_column(Integer, default=1)
    status: Mapped[str] = mapped_column(String(16), default="draft", index=True)
    # Where the topics came from, so a past-paper-derived list is never mistaken
    # for a syllabus. See docs/adr/0007.
    derived_from: Mapped[str] = mapped_column(String(64), default="unknown")
    note: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    approved_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    superseded_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class UnitTopic(Base):
    """One topic within a taxonomy version."""

    __tablename__ = "unit_topics"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    taxonomy_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("topic_taxonomies.id", ondelete="CASCADE"), index=True
    )
    course_id: Mapped[str] = mapped_column(String(36), index=True)
    name: Mapped[str] = mapped_column(String(200))
    description: Mapped[str | None] = mapped_column(Text, nullable=True)
    # Which documents suggested this topic, so a claim about it can be traced.
    provenance: Mapped[list[str] | None] = mapped_column(JSON, nullable=True)
    ordinal: Mapped[int] = mapped_column(Integer, default=0)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class PastPaperQuestion(Base):
    """One question, or one subpart of one, lifted from a past paper.

    `verified_by_user` is the gate the whole academic layer turns on: extraction
    is a suggestion until a human confirms it, and analytics read only confirmed
    rows. Enforced in the query layer, not by convention.
    """

    __tablename__ = "past_paper_questions"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    document_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("documents.id", ondelete="CASCADE"), index=True
    )
    course_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    year: Mapped[int | None] = mapped_column(Integer, nullable=True)
    exam_type: Mapped[str | None] = mapped_column(String(64), nullable=True)
    # "One", "Three" — as printed, not normalised, so it can be found on the page.
    question_number: Mapped[str] = mapped_column(String(32))
    subpart: Mapped[str | None] = mapped_column(String(16), nullable=True)
    text: Mapped[str] = mapped_column(Text)
    marks: Mapped[int | None] = mapped_column(Integer, nullable=True)
    page_no: Mapped[int] = mapped_column(Integer, default=1)
    # Which section of the paper this belongs to, and whether answering it was
    # the candidate's choice. A topic that only ever appears in optional
    # questions is weaker evidence than one nobody could avoid.
    section: Mapped[str | None] = mapped_column(String(32), nullable=True)
    optional: Mapped[bool] = mapped_column(Boolean, default=False)
    verified_by_user: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    needs_review: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class QuestionTopic(Base):
    """A question mapped onto a canonical topic, with how sure we are.

    Confidence is stored rather than thresholded away, because the correction
    queue is built from it: an uncertain mapping should be shown as uncertain,
    not quietly dropped or quietly trusted.
    """

    __tablename__ = "question_topics"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    question_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("past_paper_questions.id", ondelete="CASCADE"), index=True
    )
    topic_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("unit_topics.id", ondelete="CASCADE"), index=True
    )
    confidence: Mapped[float] = mapped_column(Float, default=0.0)
    source: Mapped[str] = mapped_column(String(16), default="model")
    verified_by_user: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class PaperSection(Base):
    """A section of a paper, and how much of it a candidate actually has to do.

    Exists because those are different numbers. A paper can print 140 marks
    while requiring 100: five optional questions worth 20 each, of which three
    are attempted. Reporting the printed total as "what the exam is worth"
    overstates every optional topic by the ratio of offered to required.
    """

    __tablename__ = "paper_sections"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    document_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("documents.id", ondelete="CASCADE"), index=True
    )
    name: Mapped[str] = mapped_column(String(32))
    questions_offered: Mapped[int] = mapped_column(Integer, default=0)
    # Equal to questions_offered for a compulsory section.
    questions_required: Mapped[int] = mapped_column(Integer, default=0)
    marks_per_question: Mapped[int | None] = mapped_column(Integer, nullable=True)
    verified_by_user: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)

    @property
    def attempt_weight(self) -> float:
        """How likely any one question here is to be answered.

        1.0 when the section is compulsory. Three of five offered gives 0.6,
        so an optional topic contributes six tenths of its printed marks to the
        attemptable total rather than all of them.
        """
        if self.questions_offered <= 0:
            return 1.0
        return min(1.0, self.questions_required / self.questions_offered)


# --- Phase 7: the deterministic planner ----------------------------------------


class StudyTask(Base):
    """A unit of study work the planner can place in a free window.

    Distinct from ``tasks`` (a generic todo the user ticks off) and from
    ``review_states`` (atomic recall, owned by FSRS). A study task is the thing
    that takes an hour: revise a topic, draft an assignment, work through a past
    paper section.

    ``remaining_minutes`` is what the planner schedules against, so a task
    half-done yesterday asks for half as much today without losing its estimate.
    """

    __tablename__ = "study_tasks"
    __table_args__ = (
        CheckConstraint("estimated_minutes > 0", name="ck_study_task_estimate"),
        CheckConstraint("remaining_minutes >= 0", name="ck_study_task_remaining"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # Plain references: courses and topics are soft-deleted, so a database
    # CASCADE would only fire on a hard delete that must not happen. Same
    # convention as the rest of the academic layer.
    course_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    topic_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    assessment_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    title: Mapped[str] = mapped_column(String(500))
    kind: Mapped[str] = mapped_column(String(32), default="revision")
    estimated_minutes: Mapped[int] = mapped_column(Integer, default=60)
    remaining_minutes: Mapped[int] = mapped_column(Integer, default=60)
    # A task can carry its own deadline, or inherit the assessment's.
    due_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    status: Mapped[str] = mapped_column(String(16), default="open", index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    completed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class TopicState(Base):
    """What the planner believes about one topic, updated only by evidence.

    ``mastery`` moves on verified attempts and on session feedback; it is never
    set by a model's opinion. ``historical_risk`` records how often work on this
    topic was planned and then not done — which is data about the plan, not a
    judgement about the user.
    """

    __tablename__ = "topic_state"
    __table_args__ = (UniqueConstraint("user_id", "topic_id", name="uq_topic_state_user_topic"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    topic_id: Mapped[str] = mapped_column(String(36), index=True)
    course_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    mastery: Mapped[float] = mapped_column(Float, default=0.0)
    # How much evidence sits behind ``mastery``. A mastery of 0.9 from two
    # attempts is not the same claim as 0.9 from forty, and the scorer damps
    # the thin one rather than trusting it.
    samples: Mapped[int] = mapped_column(Integer, default=0)
    historical_risk: Mapped[float] = mapped_column(Float, default=0.0)
    planned_count: Mapped[int] = mapped_column(Integer, default=0)
    skipped_count: Mapped[int] = mapped_column(Integer, default=0)
    minutes_studied: Mapped[int] = mapped_column(Integer, default=0)
    last_studied_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class PlannerRun(Base):
    """One planning pass: what it saw, what it decided, and under which weights.

    Written on the first day the planner runs and never backfilled — learned
    per-user weights need history, and history that was not recorded at the time
    cannot be reconstructed afterwards. ``decisions`` holds every candidate's
    component scores, including the ones that were not scheduled, because
    "why didn't you pick that?" is the more interesting question.
    """

    __tablename__ = "planner_runs"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    plan_date: Mapped[date] = mapped_column(Date, index=True)
    tz: Mapped[str] = mapped_column(String(64), default="Africa/Nairobi")
    weights_version: Mapped[str] = mapped_column(String(32))
    generated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )
    free_minutes: Mapped[int] = mapped_column(Integer, default=0)
    scheduled_minutes: Mapped[int] = mapped_column(Integer, default=0)
    candidate_count: Mapped[int] = mapped_column(Integer, default=0)
    scheduled_count: Mapped[int] = mapped_column(Integer, default=0)
    # The free windows the planner saw, and the ceilings it was working under.
    inputs: Mapped[Any] = mapped_column(JSON, default=dict)
    # Per-candidate component breakdown, scheduled or not.
    decisions: Mapped[Any] = mapped_column(JSON, default=list)


class StudyPlanItem(Base):
    """One placed block of study time.

    ``locked`` marks a block the user moved or pinned by hand. Regeneration
    plans around locked blocks rather than over them — a manual override that a
    nightly re-plan quietly discards is worse than no planner at all.
    """

    __tablename__ = "study_plan_items"
    __table_args__ = (CheckConstraint("end_at > start_at", name="ck_plan_item_time_order"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    planner_run_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    plan_date: Mapped[date] = mapped_column(Date, index=True)
    task_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    topic_id: Mapped[str | None] = mapped_column(String(36), nullable=True)
    course_id: Mapped[str | None] = mapped_column(String(36), nullable=True)
    kind: Mapped[str] = mapped_column(String(32), default="revision")
    title: Mapped[str] = mapped_column(String(500))
    start_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    end_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    minutes: Mapped[int] = mapped_column(Integer, default=0)
    priority_score: Mapped[float] = mapped_column(Float, default=0.0)
    # Deterministic reason codes, resolved to prose without an LLM.
    reasons: Mapped[Any] = mapped_column(JSON, default=list)
    components: Mapped[Any] = mapped_column(JSON, default=dict)
    locked: Mapped[bool] = mapped_column(Boolean, default=False)
    status: Mapped[str] = mapped_column(String(16), default="planned", index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class StudySession(Base):
    """What actually happened in a block — including that it did not happen.

    A skip is recorded as a session with zero minutes and outcome ``skipped``.
    Skipping is data: repeated skips at a time of day lower that slot's
    confidence so tomorrow's plan stops putting work there. They do not
    generate a reprimand, and nothing here is scored against the user.
    """

    __tablename__ = "study_sessions"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    plan_item_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    task_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    topic_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    started_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    ended_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    planned_minutes: Mapped[int] = mapped_column(Integer, default=0)
    actual_minutes: Mapped[int] = mapped_column(Integer, default=0)
    # 1 (easy) to 5 (brutal). Optional: an unrated session is still evidence.
    difficulty: Mapped[int | None] = mapped_column(SmallInteger, nullable=True)
    reflection: Mapped[str | None] = mapped_column(Text, nullable=True)
    outcome: Mapped[str] = mapped_column(String(16), default="completed", index=True)
    created_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )


# --- Phase 7B: self-knowledge and provenance -----------------------------------


class MemorySource(Base):
    """Why Jarvis believes a memory.

    The important column in the memory schema is not ``embedding`` — it is this
    table. An embedding decides what gets *retrieved*; provenance decides
    whether a claim can be *defended*. "Where did you get that?" has to resolve
    to a row somebody wrote, not to a model's recollection of having been told.

    ``Memory.source_message_id`` remains for the single originating turn. This
    generalises it: a fact can be supported by several turns, a document page,
    or an earlier memory it was derived from, and each link keeps its own time.
    """

    __tablename__ = "memory_sources"
    __table_args__ = (
        UniqueConstraint("memory_id", "source_type", "source_id", name="uq_memory_source_triple"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    memory_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("memories.id", ondelete="CASCADE"), index=True
    )
    # message | document_page | memory | tool_result | user_statement
    source_type: Mapped[str] = mapped_column(String(32), index=True)
    source_id: Mapped[str] = mapped_column(String(64))
    # When the *source* happened, which is not when the link was written: a fact
    # extracted today from a conversation last month is evidence from last month.
    source_time: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    # "stated" (the user said it), "extracted" (a model inferred it from the
    # source), "derived" (computed from other memories). A claim's strength
    # depends on which of those it is.
    relation: Mapped[str] = mapped_column(String(32), default="stated")
    excerpt: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Capability(Base):
    """One thing Jarvis can do, derived from the tool registry — never written by hand.

    A hand-maintained capability list is a list of things that were true once.
    These rows are synced from ``REGISTRY``, so "can you read my conversation
    history?" is answered by what is actually wired up. A tool that disappears
    gets ``removed_at`` rather than being deleted, so the question "could you do
    that in March?" still has an answer.
    """

    __tablename__ = "capabilities"
    __table_args__ = (UniqueConstraint("name", name="uq_capability_name"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    name: Mapped[str] = mapped_column(String(128), index=True)
    kind: Mapped[str] = mapped_column(String(32), default="tool")
    description: Mapped[str] = mapped_column(Text, default="")
    risk: Mapped[str] = mapped_column(String(16), default="READ")
    confirm_required: Mapped[bool] = mapped_column(Boolean, default=False)
    trusted_only: Mapped[bool] = mapped_column(Boolean, default=False)
    first_seen_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    last_verified_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    removed_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class SystemChange(Base):
    """One commit to Jarvis, classified and kept.

    Populated from git rather than from a model's memory of what it wrote. This
    is what turns "why does Today show room numbers?" from a plausible story
    into a citation: the commit, its date, the files, and the autonomy class the
    change would have fallen under.
    """

    __tablename__ = "system_changes"
    __table_args__ = (UniqueConstraint("git_sha", name="uq_system_change_sha"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    git_sha: Mapped[str] = mapped_column(String(40), index=True)
    subject: Mapped[str] = mapped_column(String(500))
    body: Mapped[str | None] = mapped_column(Text, nullable=True)
    author: Mapped[str] = mapped_column(String(255), default="")
    # Derived from the paths touched, deterministically. See self_knowledge.changes.
    change_class: Mapped[str] = mapped_column(String(32), default="app", index=True)
    # What ADR 0007's autonomy table would allow for this class: auto / review /
    # human. Recorded per change so the policy can be audited against history
    # before anything is ever allowed to merge itself.
    autonomy: Mapped[str] = mapped_column(String(16), default="review")
    files_changed: Mapped[Any] = mapped_column(JSON, default=list)
    insertions: Mapped[int] = mapped_column(Integer, default=0)
    deletions: Mapped[int] = mapped_column(Integer, default=0)
    occurred_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    ingested_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    deployment_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)


class Deployment(Base):
    """One release of Jarvis onto the Dell, with the SHA to go back to.

    ``rollback_target`` is the point of the row. The Dell is the only host and
    it is unreliable (N7); a deploy with no recorded way back is a deploy that
    can end the assistant.
    """

    __tablename__ = "deployments"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    git_sha: Mapped[str] = mapped_column(String(40), index=True)
    app_version: Mapped[str] = mapped_column(String(32), default="")
    artifact_digest: Mapped[str | None] = mapped_column(String(128), nullable=True)
    health: Mapped[str] = mapped_column(String(16), default="unknown", index=True)
    notes: Mapped[str | None] = mapped_column(Text, nullable=True)
    rollback_target: Mapped[str | None] = mapped_column(String(40), nullable=True)
    promoted_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )


class CapabilityState(Base):
    """Whether a capability is usable *right now*, as distinct from whether it exists.

    ``capabilities`` is structural: the tool is wired up. That is not the same
    claim as being able to act. A notification tool can be registered while the
    Android listener permission is revoked, the phone is offline, or the Dell is
    unreachable — and "I have notification capability" would then be true and
    thoroughly misleading.

    Append-only. The latest observation for a capability is its current state,
    and the ones before it are why: "why didn't you remind me on Tuesday?" is a
    question about history, so the history has to survive.
    """

    __tablename__ = "capability_states"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    capability_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("capabilities.id", ondelete="CASCADE"), index=True
    )
    # available | degraded | unavailable | unknown. "unknown" is the honest
    # default for anything never probed, and must not be reported as working.
    status: Mapped[str] = mapped_column(String(16), default="unknown", index=True)
    reason: Mapped[str | None] = mapped_column(Text, nullable=True)
    # "server" when a probe on the Dell observed it, "device" when the phone
    # reported it. A revoked Android permission is only visible from the phone.
    observed_by: Mapped[str] = mapped_column(String(16), default="server")
    observed_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )
    deployment_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)


# --- Phase 7C: temporal claims -------------------------------------------------


class Entity(Base):
    """A person, place, course or thing facts can be about.

    Deliberately thin. This is not an ontology and nothing is required to have
    one: a claim without a subject entity is still a claim. Entities exist so
    that two statements about the same thing under two names can be joined, and
    for nothing else yet.
    """

    __tablename__ = "entities"
    __table_args__ = (
        UniqueConstraint("user_id", "kind", "canonical_name", name="uq_entity_user_kind_name"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    kind: Mapped[str] = mapped_column(String(32), default="thing", index=True)
    canonical_name: Mapped[str] = mapped_column(String(255))
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class EntityAlias(Base):
    """Another name for an entity. "DS" and "COSC 434" are one course."""

    __tablename__ = "entity_aliases"
    __table_args__ = (UniqueConstraint("user_id", "alias", name="uq_entity_alias_user_alias"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    entity_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("entities.id", ondelete="CASCADE"), index=True
    )
    alias: Mapped[str] = mapped_column(String(255))
    # "stated" when the user said the names are the same; "inferred" otherwise.
    origin: Mapped[str] = mapped_column(String(16), default="stated")
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class Claim(Base):
    """A fact with a validity interval in *world* time, and a strength.

    Four different times, and conflating any two of them produces a confident
    wrong answer:

    - ``recorded_at`` — when Jarvis wrote the row down.
    - ``asserted_at`` — when the user said it.
    - ``valid_from`` / ``valid_to`` — when the fact was true **in the world**.

    "I stopped going to the gym in August", said on 1 September, is recorded and
    asserted in September and valid from August. Without the distinction, every
    historical query silently answers "when Jarvis heard about it" instead of
    "when it was true", which is a different question with a different answer.

    The text and the provenance are not duplicated here: ``memory_id`` points at
    the row that already holds both, so a claim is the *temporal and relational*
    layer over an existing memory rather than a second copy of it.
    """

    __tablename__ = "claims"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    memory_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("memories.id", ondelete="CASCADE"), index=True
    )

    # Optional structure. A claim is useful without it; filling it in is what
    # makes multi-hop questions answerable.
    subject_entity_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    subject_text: Mapped[str | None] = mapped_column(String(255), nullable=True)
    predicate: Mapped[str | None] = mapped_column(String(128), nullable=True, index=True)
    object_entity_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)
    object_text: Mapped[str | None] = mapped_column(String(500), nullable=True)

    confidence: Mapped[float] = mapped_column(Float, default=1.0)
    # 3 stated / 2 extracted / 1 derived. What lets a lecturer's confirmation
    # outrank an earlier hedge on grounds other than being newer.
    strength: Mapped[int] = mapped_column(SmallInteger, default=2, index=True)

    recorded_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )
    asserted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    valid_from: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    valid_to: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    # exact | day | month | year | unknown. A fact whose start is "sometime in
    # August" must not be stored as though it were midnight on the 1st: invented
    # precision is indistinguishable from knowledge at query time.
    valid_from_precision: Mapped[str] = mapped_column(String(16), default="exact")
    valid_to_precision: Mapped[str] = mapped_column(String(16), default="exact")

    # active | retired | disputed. Retired means something stronger replaced it.
    # Disputed means something conflicts and nothing yet outranks it — an
    # honest third state, rather than pretending the newest claim won.
    status: Mapped[str] = mapped_column(String(16), default="active", index=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    deleted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class ClaimRelation(Base):
    """How one claim stands to another.

    Supersession is not the only thing that happens between two statements, and
    treating it as if it were makes every later utterance authoritative. A
    hedge followed by a firmer statement is ``supersedes``; two hedges that
    disagree are ``contradicts`` and neither retires the other.
    """

    __tablename__ = "claim_relations"
    __table_args__ = (
        UniqueConstraint("claim_id", "related_claim_id", "relation", name="uq_claim_relation"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    claim_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("claims.id", ondelete="CASCADE"), index=True
    )
    related_claim_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("claims.id", ondelete="CASCADE"), index=True
    )
    # supersedes | contradicts | clarifies | confirms
    relation: Mapped[str] = mapped_column(String(16), index=True)
    reason: Mapped[str | None] = mapped_column(Text, nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


# --- Phase 7D: context and consent ---------------------------------------------


class SensorConsent(Base):
    """What Jarvis is allowed to observe, as data rather than as a setting.

    Consent has to be enforceable, which means it has to be queryable. A rule
    living in a config file or a prompt is a rule nothing checks at the moment an
    event arrives.

    ``upload_mode`` is the load-bearing column. ``features_only`` means the
    device may send derived numbers — ``social_screen_minutes_30m=22`` — and
    never the raw material they came from. There is deliberately no mode that
    permits raw coordinates or message text.
    """

    __tablename__ = "sensor_consent"
    __table_args__ = (UniqueConstraint("user_id", "source", name="uq_sensor_consent_user_source"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # app_usage | screen | notifications | place | activity | device | finance
    source: Mapped[str] = mapped_column(String(32), index=True)
    enabled: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    purpose: Mapped[str] = mapped_column(String(255), default="")
    # features_only | none. There is no "raw".
    upload_mode: Mapped[str] = mapped_column(String(16), default="features_only")
    on_device_retention_hours: Mapped[int] = mapped_column(Integer, default=24)
    server_retention_days: Mapped[int] = mapped_column(Integer, default=90)
    # Which apps this source may report at all, when it reports per-app things.
    package_allowlist: Mapped[Any] = mapped_column(JSON, default=list)
    policy_version: Mapped[int] = mapped_column(Integer, default=1)
    granted_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    revoked_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    updated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), onupdate=func.now()
    )


class ContextEvent(Base):
    """One normalised observation about the user's situation.

    Append-only, and idempotent on ``event_id`` (N6): the phone drains an outbox
    over an unreliable link, so the same event arrives twice as a matter of
    course rather than as an error.

    ``features`` holds derived values only. What the device saw — the
    coordinates, the notification text, the per-second app switches — stays on
    the device. The server is the long-term reasoning computer; the phone is the
    sensor computer and the privacy boundary.
    """

    __tablename__ = "context_events"
    __table_args__ = (UniqueConstraint("user_id", "event_id", name="uq_context_event_user_event"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # Client-generated, stable across retries. The idempotency key.
    event_id: Mapped[str] = mapped_column(String(64), index=True)
    device_id: Mapped[str] = mapped_column(String(64), default="")
    source: Mapped[str] = mapped_column(String(32), index=True)
    type: Mapped[str] = mapped_column(String(48), index=True)
    occurred_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    received_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    # behavioural | sensitive | financial. Drives retention and what may be shown.
    privacy_class: Mapped[str] = mapped_column(String(16), default="behavioural", index=True)
    features: Mapped[Any] = mapped_column(JSON, default=dict)
    schema_version: Mapped[int] = mapped_column(Integer, default=1)
    # Set from the consent row's retention at write time, so a later consent
    # change cannot retroactively extend how long something is kept.
    expires_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )


class DayDigest(Base):
    """One of his days as the phone's sensors summed it, waiting for the P4 (Brief v2, milestone 1).

    The phone queues each finished day through the outbox, idempotent on ``digest_id``
    (``digest:YYYY-MM-DD``); the Dell stores it without calling a model, and the reflection job
    works through the backlog oldest first whenever the Dell is on. A day counts as read only
    once its ``result`` is stored, so a run cut off by heat or a switch-off is simply run again.
    Kept 12 weeks (his answer, 14 Oct 2026).
    """

    __tablename__ = "day_digests"
    __table_args__ = (UniqueConstraint("user_id", "digest_id", name="uq_day_digest_user_id"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    digest_id: Mapped[str] = mapped_column(String(40))
    day: Mapped[date] = mapped_column(Date, index=True)
    payload: Mapped[Any] = mapped_column(JSON, default=dict)
    received_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    processed_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    result: Mapped[Any | None] = mapped_column(JSON, nullable=True)
    model: Mapped[str | None] = mapped_column(String(255), nullable=True)
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    error: Mapped[str | None] = mapped_column(String(500), nullable=True)


class KnowledgeRecord(Base):
    """Something the P4 thinks Skye could learn about him: a hypothesis until he answers (Brief v2,
    milestone 3, 2026-10-14).

    Not a Phase 7C ``Claim``: claims are facts recall answers from, and a guess stored as one would
    be said back as true. A record names one of the phone's open keys ("band:classday|LATE",
    "place:KINGS") and a value from its closed list, with the lines of the day it rests on. Only his
    answer moves it from ``proposed`` to ``confirmed`` or ``rejected``. Past ``review_at`` it steers
    nothing. ``source`` is the reading it came from (``digest:YYYY-MM-DD``, ``week:YYYY-MM-DD``):
    reading that day or week again replaces its proposed records.
    """

    __tablename__ = "knowledge_records"
    __table_args__ = (
        UniqueConstraint("user_id", "source", "key", name="uq_knowledge_record_source_key"),
    )

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    source: Mapped[str] = mapped_column(String(40), index=True)
    key: Mapped[str] = mapped_column(String(80), index=True)
    # routine (a week's pattern) | preference (a day's guess) | change | question
    kind: Mapped[str] = mapped_column(String(16), default="preference")
    claim: Mapped[str] = mapped_column(String(300))
    value: Mapped[str | None] = mapped_column(String(60), nullable=True)
    evidence: Mapped[Any] = mapped_column(JSON, default=list)
    digest_ids: Mapped[Any] = mapped_column(JSON, default=list)
    # proposed | confirmed | rejected
    status: Mapped[str] = mapped_column(String(16), default="proposed", index=True)
    model: Mapped[str | None] = mapped_column(String(255), nullable=True)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    updated_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)
    review_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    answered_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class PhoneReading(Base):
    """A line the phone's small model labelled, sent for the P4 to check (15 Oct, Brian: "the p4
    becomes the teacher for the local model"). The P4 reads it again with the Dell's own checked
    reader; where the two disagree and the Dell's reading is backed by the line, it is a lesson the
    phone fetches and uses as an example. The phone model's weights are never retrained."""

    __tablename__ = "phone_readings"
    __table_args__ = (UniqueConstraint("user_id", "line_id", name="uq_phone_reading_line"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    line_id: Mapped[str] = mapped_column(String(40))
    conversation: Mapped[str] = mapped_column(String(120))
    is_group: Mapped[bool] = mapped_column(Boolean, default=True)
    sender: Mapped[str | None] = mapped_column(String(80), nullable=True)
    text: Mapped[str] = mapped_column(String(1200))
    said_at: Mapped[str] = mapped_column(String(40))
    phone_kind: Mapped[str] = mapped_column(String(16))
    received_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )
    checked_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    teacher_kind: Mapped[str | None] = mapped_column(String(16), nullable=True)
    teacher_confidence: Mapped[float | None] = mapped_column(Float, nullable=True)
    lesson: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    attempts: Mapped[int] = mapped_column(Integer, default=0)


class WeekReflection(Base):
    """A week of his days read together on Sunday evening (Brief v2, milestone 3): one row per week
    so a Dell that was off on Sunday catches it up once, and a week with nothing to ask is still
    done."""

    __tablename__ = "week_reflections"
    __table_args__ = (UniqueConstraint("user_id", "week_start", name="uq_week_reflection_user"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    week_start: Mapped[date] = mapped_column(Date, index=True)
    processed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    result: Mapped[Any | None] = mapped_column(JSON, nullable=True)
    model: Mapped[str | None] = mapped_column(String(255), nullable=True)
    attempts: Mapped[int] = mapped_column(Integer, default=0)
    error: Mapped[str | None] = mapped_column(String(500), nullable=True)


class ContextSnapshot(Base):
    """The reduced current situation, recomputed from events.

    A cache, never an authority: everything here is reconstructable from
    ``context_events``, and is thrown away and rebuilt when consent changes.
    """

    __tablename__ = "context_snapshots"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    computed_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )
    features: Mapped[Any] = mapped_column(JSON, default=dict)
    # How stale the newest event behind this snapshot was.
    newest_event_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


# --- Phase 7E: prediction and intervention -------------------------------------


class DailyBrief(Base):
    """One short brief per day, written at night by the only model job left.

    ``inputs`` is what it read — the timetable, the deadlines, the review
    count, the week's logged blocks — stored beside the text so the sentence
    can be checked against the rows. ``model`` says who wrote it: "model", or
    "deterministic" when the facts were written out plainly because the model
    was unavailable or failed (``error`` says which).
    """

    __tablename__ = "daily_briefs"
    __table_args__ = (UniqueConstraint("user_id", "brief_date", name="uq_daily_brief_user_day"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    brief_date: Mapped[date] = mapped_column(Date, index=True)
    text: Mapped[str] = mapped_column(Text, default="")
    inputs: Mapped[Any] = mapped_column(JSON, default=dict)
    model: Mapped[str] = mapped_column(String(32), default="deterministic")
    error: Mapped[str | None] = mapped_column(String(500), nullable=True)
    generated_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now()
    )


class Prediction(Base):
    """One shadow-mode prediction and, later, what actually happened.

    Written before any model is allowed to act. A prediction with no recorded
    outcome is worthless for learning, and an outcome recorded after the fact
    from memory is worse than worthless, so both are rows and the second is
    written by whatever observed it.
    """

    __tablename__ = "predictions"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # e.g. starts_planned_block, accepts_nudge
    target: Mapped[str] = mapped_column(String(64), index=True)
    model_version: Mapped[str] = mapped_column(String(32), default="")
    features: Mapped[Any] = mapped_column(JSON, default=dict)
    predicted: Mapped[float] = mapped_column(Float, default=0.0)
    predicted_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )
    # None until observed. Never inferred.
    outcome: Mapped[bool | None] = mapped_column(Boolean, nullable=True)
    observed_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class Recommendation(Base):
    """One intervention decision, including the decision not to intervene.

    ``DO_NOTHING`` is a first-class action and is logged like any other. A
    system that only records the times it spoke cannot learn when silence was
    right, and would drift toward speaking more because that is all it can see.

    ``propensity`` is the probability the policy assigned to the action it
    chose. Without it, the log cannot be used for off-policy evaluation later —
    and it cannot be reconstructed after the fact.
    """

    __tablename__ = "recommendations"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    policy_version: Mapped[str] = mapped_column(String(32), index=True)
    decided_at: Mapped[datetime] = mapped_column(
        DateTime(timezone=True), server_default=func.now(), index=True
    )
    context: Mapped[Any] = mapped_column(JSON, default=dict)
    candidates: Mapped[Any] = mapped_column(JSON, default=list)
    action: Mapped[str] = mapped_column(String(48), index=True)
    # What the gates approved and the holdout then withheld, on the rows where
    # ``action`` is DO_NOTHING and ``suppressed_by`` is "holdout". The control
    # group is only usable if it says what it was a control *for*.
    withheld_action: Mapped[str | None] = mapped_column(String(48), nullable=True)
    propensity: Mapped[float] = mapped_column(Float, default=1.0)
    # Deterministic codes, shown to the user as "why did you say that?".
    reasons: Mapped[Any] = mapped_column(JSON, default=list)
    # Which gate stopped it, when nothing was shown. The most useful column
    # here: it says why Jarvis stayed quiet, which is most of the time.
    suppressed_by: Mapped[str | None] = mapped_column(String(48), nullable=True, index=True)
    delivered: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    # accepted | dismissed | ignored | stop_this
    response: Mapped[str | None] = mapped_column(String(24), nullable=True, index=True)
    responded_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    # What happened afterwards, independent of what the user tapped.
    objective_outcome: Mapped[Any] = mapped_column(JSON, default=dict)
    reward: Mapped[float | None] = mapped_column(Float, nullable=True)
    # The shadow prediction made for this nudge ("will he act on it?"), so the
    # response can become its outcome. Null on plain silences.
    prediction_id: Mapped[str | None] = mapped_column(String(36), nullable=True)


class CommandJob(Base):
    """One unit of work that outlived the request that asked for it.

    A chat turn has to finish before the client gives up. Work that legitimately
    takes minutes had nowhere to live, so it hit the timeout and produced "I did
    not complete that message in time — retry", throwing away everything it had
    already done. This row is where that work lives instead: it is created
    *before* any material work begins, so the acknowledgement the user gets is
    backed by something real rather than by an intention.

    Resumable in the same sense ``ingestion_jobs`` is, and for the same reason.
    ``checkpoint`` holds the conversation state as of the last completed step,
    so a resume continues rather than restarts, and completed side effects are
    recorded in ``job_side_effects`` rather than being re-derived from it.

    See ADR 0009.
    """

    __tablename__ = "command_jobs"

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    # Where the answer goes back to. A job with no conversation would have
    # nowhere to deliver, which is the same as not finishing.
    conversation_id: Mapped[str] = mapped_column(String(36), index=True)
    # The user's message this job serves, so a resumed job can mark it complete.
    message_id: Mapped[str | None] = mapped_column(String(36), nullable=True)
    request: Mapped[str] = mapped_column(Text)

    # QUEUED | PLANNING | RUNNING | WAITING_FOR_APPROVAL | RETRYING
    #       | COMPLETED | FAILED | CANCELLED
    state: Mapped[str] = mapped_column(String(32), default="QUEUED", index=True)
    lane: Mapped[str] = mapped_column(String(24), default="durable")
    # Why this lane, in words. A lane choice nobody can explain is a lane choice
    # nobody can correct.
    lane_reason: Mapped[str] = mapped_column(String(255), default="")
    # The model role this job runs at. Recorded because the whole point of the
    # durable lane is that hard work keeps its reasoning effort.
    reasoning_role: Mapped[str] = mapped_column(String(24), default="default")

    plan: Mapped[Any] = mapped_column(JSON, default=list)
    current_step: Mapped[int] = mapped_column(Integer, default=0)
    completed_steps: Mapped[Any] = mapped_column(JSON, default=list)
    # The resume point: the conversation as of the last completed step.
    checkpoint: Mapped[Any] = mapped_column(JSON, default=dict)
    # Appended when a stage begins, never when it ends. Persisted rather than
    # held in memory because a job outlives every process that watches it.
    progress: Mapped[Any] = mapped_column(JSON, default=list)

    attempts: Mapped[int] = mapped_column(Integer, default=0)
    max_attempts: Mapped[int] = mapped_column(Integer, default=3)
    # Held by the worker currently running this job. An expired lease is how a
    # job orphaned by a crash gets picked up again rather than sitting in
    # RUNNING for ever.
    lease_expires_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    # The interactive turn's budget, kept for the record: it is why this job
    # exists at all.
    deadline_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)

    pending_action_id: Mapped[str | None] = mapped_column(String(36), nullable=True, index=True)

    failure_step: Mapped[str | None] = mapped_column(String(255), nullable=True)
    failure_reason: Mapped[str | None] = mapped_column(Text, nullable=True)

    result: Mapped[str | None] = mapped_column(Text, nullable=True)
    # Whether the result reached the conversation. Separate from `state` on
    # purpose: work that finished but could not be delivered is not failed
    # work, and re-running it would repeat every side effect it already had.
    delivered: Mapped[bool] = mapped_column(Boolean, default=False, index=True)
    delivery_attempts: Mapped[int] = mapped_column(Integer, default=0)
    delivery_error: Mapped[str | None] = mapped_column(Text, nullable=True)

    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())
    started_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)
    finished_at: Mapped[datetime | None] = mapped_column(DateTime(timezone=True), nullable=True)


class JobSideEffect(Base):
    """A consequential call this job has already made.

    The unique constraint is the guarantee. "Do not repeat a completed side
    effect" is otherwise a property of control flow, which restarts, retries and
    resumes are all very good at violating — here a second attempt at the same
    key cannot insert, so it returns the recorded outcome instead of calling the
    tool again.

    Generalised from the rule ``ingestion_jobs`` has followed since Phase 4:
    retrying a stage must not duplicate its effects.
    """

    __tablename__ = "job_side_effects"
    __table_args__ = (UniqueConstraint("job_id", "idempotency_key", name="uq_job_effect_key"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    job_id: Mapped[str] = mapped_column(
        String(36), ForeignKey("command_jobs.id", ondelete="CASCADE"), index=True
    )
    idempotency_key: Mapped[str] = mapped_column(String(128))
    tool: Mapped[str] = mapped_column(String(255))
    step: Mapped[int] = mapped_column(Integer, default=0)
    status: Mapped[str] = mapped_column(String(32), default="ok")
    # The tool's own output, replayed verbatim on a repeat rather than re-run.
    result: Mapped[Any] = mapped_column(JSON, default=dict)
    created_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), server_default=func.now())


class TermKnowledge(Base):
    """What a word in his world means, looked up when Skye meets it (2026-11-03, Brian: "does the ai
    even know what
    rotaract is, does she even research stuff from the internet she doesn't know or are you still
    spoon feeding her?").

    World knowledge, not knowledge about him: the term alone ("Rotaract", "AIESEC") went to the web,
    never the message
    it came in. ``source`` is where the summary came from (a Wikipedia or DuckDuckGo URL); past
    ``expires_at`` it is
    looked up again. ``summary`` is empty when nothing was found, so a dead end is not asked again
    every day.
    """

    __tablename__ = "term_knowledge"
    __table_args__ = (UniqueConstraint("user_id", "term", name="uq_term_knowledge_term"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    term: Mapped[str] = mapped_column(String(60))
    summary: Mapped[str] = mapped_column(String(600), default="")
    source: Mapped[str] = mapped_column(String(300), default="")
    fetched_at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
    expires_at: Mapped[datetime] = mapped_column(DateTime(timezone=True), index=True)


class FilmTitle(Base):
    """A film or series from IMDb's own data (2026-11-04), and what the P4 made of its plot.
    ``rating`` and ``votes`` are
    IMDb's numbers, refreshed weekly, and never pass through a model; ``traits`` ({"romance": 3,
    "funny": 2}) and ``tone``
    are the P4's reading, empty until ``judged_at``. ``source`` is the article it read."""

    __tablename__ = "film_titles"
    __table_args__ = (UniqueConstraint("user_id", "imdb_id", name="uq_film_titles_imdb"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    imdb_id: Mapped[str] = mapped_column(String(16))
    kind: Mapped[str] = mapped_column(String(10))
    title: Mapped[str] = mapped_column(String(200))
    norm: Mapped[str] = mapped_column(String(200), index=True)
    year: Mapped[int | None] = mapped_column(Integer, nullable=True)
    runtime_min: Mapped[int | None] = mapped_column(Integer, nullable=True)
    genres: Mapped[str] = mapped_column(String(100), default="")
    rating: Mapped[float] = mapped_column(Float)
    votes: Mapped[int] = mapped_column(Integer)
    traits: Mapped[dict[str, int] | None] = mapped_column(JSON, nullable=True)
    tone: Mapped[str | None] = mapped_column(String(10), nullable=True)
    pitch: Mapped[str | None] = mapped_column(String(300), nullable=True)
    source: Mapped[str | None] = mapped_column(String(300), nullable=True)
    judged_at: Mapped[datetime | None] = mapped_column(
        DateTime(timezone=True), nullable=True, index=True
    )
    judge_tries: Mapped[int] = mapped_column(Integer, default=0, server_default="0")


class FilmFeedback(Base):
    """What he said about a title: watching, loved, fine or nope, and the mood he picked it in.
    Idempotent on the phone's
    ``event_id``. His verdicts are what move his taste ([app.films.slate.taste])."""

    __tablename__ = "film_feedback"
    __table_args__ = (UniqueConstraint("user_id", "event_id", name="uq_film_feedback_event"),)

    id: Mapped[str] = mapped_column(String(36), primary_key=True, default=_uuid)
    user_id: Mapped[str] = mapped_column(String(255), index=True)
    event_id: Mapped[str] = mapped_column(String(64))
    imdb_id: Mapped[str] = mapped_column(String(16))
    verdict: Mapped[str] = mapped_column(String(10))
    mood: Mapped[str | None] = mapped_column(String(20), nullable=True)
    at: Mapped[datetime] = mapped_column(DateTime(timezone=True))
