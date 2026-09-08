"""keep the original file, track ingestion, and make pages correctable

Revision ID: 0015_documents
Revises: 0014_undo
Create Date: 2026-09-08

Ingestion used to extract text and throw the bytes away, so a bad OCR result
could never be re-read and a transcription could never be checked against what
was actually on the page. The original is now kept in object storage, the
pipeline records where it got to, and every page can be corrected by hand with
the machine's attempt preserved underneath.
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0015_documents"
down_revision: str | None = "0014_undo"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    # Where the original lives. Keys are uuid-based, never the filename, so a
    # registration number in a filename never becomes part of a storage path.
    op.add_column("documents", sa.Column("storage_key", sa.String(500), nullable=True))
    op.add_column("documents", sa.Column("size_bytes", sa.Integer(), nullable=True))
    op.add_column(
        "documents",
        sa.Column("needs_review", sa.Boolean(), nullable=False, server_default=sa.text("false")),
    )
    op.add_column("documents", sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True))
    op.create_index("ix_documents_deleted_at", "documents", ["deleted_at"])

    # Per-page correction. The machine's attempt is preserved so a correction
    # can be compared with what it replaced.
    op.add_column("document_pages", sa.Column("original_text", sa.Text(), nullable=True))
    op.add_column(
        "document_pages",
        sa.Column("needs_review", sa.Boolean(), nullable=False, server_default=sa.text("false")),
    )
    op.add_column(
        "document_pages", sa.Column("reviewed_at", sa.DateTime(timezone=True), nullable=True)
    )

    op.create_table(
        "ingestion_jobs",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column(
            "document_id",
            sa.String(36),
            sa.ForeignKey("documents.id", ondelete="CASCADE"),
            nullable=False,
        ),
        # The last stage that completed, so a retry resumes rather than restarts.
        sa.Column("stage", sa.String(32), nullable=False, server_default="queued"),
        sa.Column("status", sa.String(32), nullable=False, server_default="queued"),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("pages_done", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("pages_total", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("error", sa.Text(), nullable=True),
        sa.Column("started_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("finished_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
    )
    op.create_index("ix_ingestion_jobs_user_id", "ingestion_jobs", ["user_id"])
    op.create_index("ix_ingestion_jobs_document_id", "ingestion_jobs", ["document_id"])


def downgrade() -> None:
    op.drop_index("ix_ingestion_jobs_document_id", table_name="ingestion_jobs")
    op.drop_index("ix_ingestion_jobs_user_id", table_name="ingestion_jobs")
    op.drop_table("ingestion_jobs")

    op.drop_column("document_pages", "reviewed_at")
    op.drop_column("document_pages", "needs_review")
    op.drop_column("document_pages", "original_text")

    op.drop_index("ix_documents_deleted_at", table_name="documents")
    op.drop_column("documents", "deleted_at")
    op.drop_column("documents", "needs_review")
    op.drop_column("documents", "size_bytes")
    op.drop_column("documents", "storage_key")
