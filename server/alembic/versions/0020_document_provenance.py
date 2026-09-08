"""document provenance, corpus scoping, and paper section structure

Revision ID: 0020_provenance
Revises: 0019_papers
Create Date: 2026-09-08

Synthetic test material reads exactly like the real thing — that is what makes
it useful for testing and dangerous in production. A generated COSC 434 paper
would answer questions confidently, cite a correct page, and be fiction, so
provenance is recorded at ingestion and enforced in the query layer rather than
inferred from how official a document looks.

`synthetic` is the column everything filters on. `source_kind`, `authority` and
`collection_id` carry the detail: which pack it arrived in, whether the
university issued it, and whether it can back a claim.

Also splits printed marks from attemptable marks. A paper can print 140 while
requiring 100 — five optional questions of 20, three attempted — and treating
the printed total as the exam's weight overstates every optional topic.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0020_provenance"
down_revision = "0019_papers"
branch_labels = None
depends_on = None


def upgrade() -> None:
    # Existing documents are the user's own real uploads: not synthetic, not
    # university-issued. That is the honest default for what is already there.
    op.add_column(
        "documents",
        sa.Column("source_kind", sa.String(32), nullable=False, server_default="user_upload"),
    )
    op.add_column(
        "documents",
        sa.Column("synthetic", sa.Boolean(), nullable=False, server_default=sa.text("false")),
    )
    op.add_column(
        "documents", sa.Column("authority", sa.String(32), nullable=False, server_default="user")
    )
    op.add_column("documents", sa.Column("collection_id", sa.String(64), nullable=True))
    op.create_index("ix_documents_source_kind", "documents", ["source_kind"])
    op.create_index("ix_documents_synthetic", "documents", ["synthetic"])
    op.create_index("ix_documents_collection_id", "documents", ["collection_id"])

    op.add_column("past_paper_questions", sa.Column("section", sa.String(32), nullable=True))
    op.add_column(
        "past_paper_questions",
        sa.Column("optional", sa.Boolean(), nullable=False, server_default=sa.text("false")),
    )

    op.create_table(
        "paper_sections",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "document_id",
            sa.String(36),
            sa.ForeignKey("documents.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("name", sa.String(32), nullable=False),
        sa.Column("questions_offered", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("questions_required", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("marks_per_question", sa.Integer(), nullable=True),
        sa.Column(
            "verified_by_user", sa.Boolean(), nullable=False, server_default=sa.text("false")
        ),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("ix_paper_sections_document_id", "paper_sections", ["document_id"])
    op.create_index(
        "uq_paper_section_name",
        "paper_sections",
        ["document_id", "name"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
        sqlite_where=sa.text("deleted_at IS NULL"),
    )


def downgrade() -> None:
    op.drop_table("paper_sections")
    op.drop_column("past_paper_questions", "optional")
    op.drop_column("past_paper_questions", "section")
    op.drop_index("ix_documents_collection_id", table_name="documents")
    op.drop_index("ix_documents_synthetic", table_name="documents")
    op.drop_index("ix_documents_source_kind", table_name="documents")
    op.drop_column("documents", "collection_id")
    op.drop_column("documents", "authority")
    op.drop_column("documents", "synthetic")
    op.drop_column("documents", "source_kind")
