"""near-duplicate document grouping

Revision ID: 0018_dupes
Revises: 0017_memory
Create Date: 2026-09-08

Two scans of the same exam paper are different files with different hashes, so
deduplication by sha256 never saw them. They still answer every question
identically, which meant retrieval could fill its results with copies and no
ranking could prefer one over the other, because there was nothing to prefer on.

Grouping them is not merging them: both rows keep their own file, pages, and
provenance, and either can still be opened and cited. The group only says "for
ranking purposes these are the same document".
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0018_dupes"
down_revision = "0017_memory"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("documents", sa.Column("duplicate_group_id", sa.String(36), nullable=True))
    op.add_column("documents", sa.Column("canonical_document_id", sa.String(36), nullable=True))
    op.create_index(
        "ix_documents_duplicate_group_id", "documents", ["duplicate_group_id"], unique=False
    )


def downgrade() -> None:
    op.drop_index("ix_documents_duplicate_group_id", table_name="documents")
    op.drop_column("documents", "canonical_document_id")
    op.drop_column("documents", "duplicate_group_id")
