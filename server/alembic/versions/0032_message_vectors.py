"""message_vectors: his messages, embedded on the P4 for recall

Revision ID: 0032_message_vectors
Revises: 0031_daily_briefs
Create Date: 2026-10-14

Brian, 2026-10-13: "so that's the only thing the TESLA P4, the data center machine can do?". Every
message notification is embedded by embeddinggemma on the P4 (a 10-minute job), so Skye recalls
what was said weeks back. A row belongs to its context event and goes with it.

Kept in the chain because the Dell's database was upgraded to it on 2026-10-14 before the recall work
was stopped (Brian: "stop"); nothing writes or reads the table. The code is set aside, not shipped.
"""

from __future__ import annotations

import sqlalchemy as sa
from pgvector.sqlalchemy import Vector

from alembic import op

revision = "0032_message_vectors"
down_revision = "0031_daily_briefs"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "message_vectors",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "event_id",
            sa.String(36),
            sa.ForeignKey("context_events.id", ondelete="CASCADE"),
            nullable=False,
            unique=True,
        ),
        sa.Column("occurred_at", sa.DateTime(timezone=True), nullable=False, index=True),
        sa.Column("chat", sa.String(255), nullable=False, server_default=""),
        sa.Column("sender", sa.String(255), nullable=True),
        sa.Column("text", sa.Text(), nullable=False),
        sa.Column("embedding", Vector(768), nullable=True),
        sa.Column("embedding_model", sa.String(128), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()
        ),
    )
    op.execute(
        "CREATE INDEX ix_message_vectors_embedding_hnsw ON message_vectors "
        "USING hnsw (embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64)"
    )


def downgrade() -> None:
    op.drop_index("ix_message_vectors_embedding_hnsw", table_name="message_vectors")
    op.drop_table("message_vectors")
