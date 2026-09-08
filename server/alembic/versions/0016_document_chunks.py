"""retrievable chunks with real embeddings and page provenance

Revision ID: 0016_chunks
Revises: 0015_documents
Create Date: 2026-09-08

Retrieval previously covered notes and memories only, so asking a question
about course material had nothing to search. A chunk carries the page it came
from, because an answer without the page that supports it is not an answer —
it is a guess with a citation-shaped hole.

The embedding dimension is fixed at index creation. 768 matches the existing
vector columns; changing it is a migration and a full re-embed, never a config
edit. See docs/adr/0003-embeddings.md.
"""

from collections.abc import Sequence

import sqlalchemy as sa
from pgvector.sqlalchemy import Vector
from sqlalchemy.dialects.postgresql import TSVECTOR

from alembic import op

revision: str = "0016_chunks"
down_revision: str | None = "0015_documents"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

EMBEDDING_DIM = 768


def upgrade() -> None:
    op.create_table(
        "document_chunks",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column(
            "document_id",
            sa.String(36),
            sa.ForeignKey("documents.id", ondelete="CASCADE"),
            nullable=False,
        ),
        # The page is the citation. Nullable only because a chunk may span two.
        sa.Column(
            "page_id",
            sa.String(36),
            sa.ForeignKey("document_pages.id", ondelete="CASCADE"),
            nullable=True,
        ),
        sa.Column("page_no", sa.Integer(), nullable=False),
        sa.Column(
            "course_id",
            sa.String(36),
            sa.ForeignKey("courses.id", ondelete="SET NULL"),
            nullable=True,
        ),
        sa.Column("doc_type", sa.String(64), nullable=False, server_default="other"),
        # Where in the document, so chunks can be re-assembled in order.
        sa.Column("ordinal", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("heading", sa.String(500), nullable=True),
        sa.Column("text", sa.Text(), nullable=False),
        sa.Column("embedding", Vector(EMBEDDING_DIM), nullable=True),
        # Recorded per row so a re-embed is a batch migration with an A/B, not
        # an in-place rewrite that silently mixes two vector spaces.
        sa.Column("embedding_model", sa.String(128), nullable=True),
        sa.Column("embedding_version", sa.String(64), nullable=True),
        sa.Column("embedding_created_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("tsv", TSVECTOR(), sa.Computed("to_tsvector('english', text)", persisted=True)),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
    )
    op.create_index("ix_document_chunks_user_id", "document_chunks", ["user_id"])
    op.create_index("ix_document_chunks_document_id", "document_chunks", ["document_id"])
    op.create_index("ix_document_chunks_course_id", "document_chunks", ["course_id"])
    # Lexical half of hybrid retrieval.
    op.create_index("ix_document_chunks_tsv", "document_chunks", ["tsv"], postgresql_using="gin")
    # IVFFlat first: it builds in seconds on a corpus this size. Benchmark HNSW
    # when the corpus is real and record the numbers before switching.
    op.execute(
        "CREATE INDEX ix_document_chunks_embedding ON document_chunks "
        "USING ivfflat (embedding vector_cosine_ops) WITH (lists = 100)"
    )


def downgrade() -> None:
    op.execute("DROP INDEX IF EXISTS ix_document_chunks_embedding")
    op.drop_index("ix_document_chunks_tsv", table_name="document_chunks")
    op.drop_index("ix_document_chunks_course_id", table_name="document_chunks")
    op.drop_index("ix_document_chunks_document_id", table_name="document_chunks")
    op.drop_index("ix_document_chunks_user_id", table_name="document_chunks")
    op.drop_table("document_chunks")
