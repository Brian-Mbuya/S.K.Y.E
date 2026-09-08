"""past-paper intelligence: topic taxonomy, extracted questions, topic mappings

Revision ID: 0019_papers
Revises: 0018_dupes
Create Date: 2026-09-08

The taxonomy is versioned rather than mutable because everything computed from
it — which topics carry marks, where coverage is weak — only means anything
relative to the list it was computed against. Renaming a topic under a stored
signal rewrites history silently.

Questions and their topic mappings both carry `verified_by_user`, and analytics
read only verified rows. Extraction is a suggestion until a human confirms it.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0019_papers"
down_revision = "0018_dupes"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "topic_taxonomies",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        # A plain reference, not a foreign key: courses are soft-deleted, so a
        # database CASCADE could only fire on a hard delete that must not happen.
        sa.Column("course_id", sa.String(36), nullable=False),
        sa.Column("version", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("status", sa.String(16), nullable=False, server_default="draft"),
        sa.Column("derived_from", sa.String(64), nullable=False, server_default="unknown"),
        sa.Column("note", sa.Text(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("approved_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("superseded_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("ix_topic_taxonomies_course_id", "topic_taxonomies", ["course_id"])
    op.create_index("ix_topic_taxonomies_status", "topic_taxonomies", ["status"])
    # One approved taxonomy per unit at a time: two would make "the canonical
    # topic list" ambiguous, and every signal downstream depends on it.
    op.create_index(
        "uq_one_approved_taxonomy_per_course",
        "topic_taxonomies",
        ["course_id"],
        unique=True,
        postgresql_where=sa.text("status = 'approved'"),
        sqlite_where=sa.text("status = 'approved'"),
    )

    op.create_table(
        "unit_topics",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "taxonomy_id",
            sa.String(36),
            sa.ForeignKey("topic_taxonomies.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("course_id", sa.String(36), nullable=False),
        sa.Column("name", sa.String(200), nullable=False),
        sa.Column("description", sa.Text(), nullable=True),
        sa.Column("provenance", sa.JSON(), nullable=True),
        sa.Column("ordinal", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("ix_unit_topics_taxonomy_id", "unit_topics", ["taxonomy_id"])
    op.create_index("ix_unit_topics_course_id", "unit_topics", ["course_id"])

    op.create_table(
        "past_paper_questions",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "document_id",
            sa.String(36),
            sa.ForeignKey("documents.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("course_id", sa.String(36), nullable=True),
        sa.Column("year", sa.Integer(), nullable=True),
        sa.Column("exam_type", sa.String(64), nullable=True),
        sa.Column("question_number", sa.String(32), nullable=False),
        sa.Column("subpart", sa.String(16), nullable=True),
        sa.Column("text", sa.Text(), nullable=False),
        sa.Column("marks", sa.Integer(), nullable=True),
        sa.Column("page_no", sa.Integer(), nullable=False, server_default="1"),
        sa.Column(
            "verified_by_user", sa.Boolean(), nullable=False, server_default=sa.text("false")
        ),
        sa.Column("needs_review", sa.Boolean(), nullable=False, server_default=sa.text("false")),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("ix_ppq_document_id", "past_paper_questions", ["document_id"])
    op.create_index("ix_ppq_course_id", "past_paper_questions", ["course_id"])
    op.create_index("ix_ppq_verified", "past_paper_questions", ["verified_by_user"])
    # Re-extracting a paper must update its questions, not double them — which
    # would double every mark and inflate every signal.
    op.create_index(
        "uq_ppq_document_question",
        "past_paper_questions",
        ["document_id", "question_number", "subpart"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
        sqlite_where=sa.text("deleted_at IS NULL"),
    )

    op.create_table(
        "question_topics",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "question_id",
            sa.String(36),
            sa.ForeignKey("past_paper_questions.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "topic_id",
            sa.String(36),
            sa.ForeignKey("unit_topics.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("confidence", sa.Float(), nullable=False, server_default="0"),
        sa.Column("source", sa.String(16), nullable=False, server_default="model"),
        sa.Column(
            "verified_by_user", sa.Boolean(), nullable=False, server_default=sa.text("false")
        ),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("ix_qt_question_id", "question_topics", ["question_id"])
    op.create_index("ix_qt_topic_id", "question_topics", ["topic_id"])
    op.create_index("ix_qt_verified", "question_topics", ["verified_by_user"])
    op.create_index(
        "uq_qt_question_topic",
        "question_topics",
        ["question_id", "topic_id"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
        sqlite_where=sa.text("deleted_at IS NULL"),
    )


def downgrade() -> None:
    op.drop_table("question_topics")
    op.drop_table("past_paper_questions")
    op.drop_table("unit_topics")
    op.drop_table("topic_taxonomies")
