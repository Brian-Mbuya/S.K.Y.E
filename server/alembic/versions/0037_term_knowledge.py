"""term_knowledge: what a word in his world means, looked up on the web (2026-11-03)

Revision ID: 0037_term_knowledge
Revises: 0036_task_client_event
Create Date: 2026-11-03

Brian: "does the ai even know what rotaract is … or are you still spoon feeding her?". The term alone is looked up
(Wikipedia, DuckDuckGo) and kept with its source and an expiry, for the P4's prompts and the phone's reader.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0037_term_knowledge"
down_revision = "0036_task_client_event"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "term_knowledge",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column("term", sa.String(60), nullable=False),
        sa.Column("summary", sa.String(600), nullable=False, server_default=""),
        sa.Column("source", sa.String(300), nullable=False, server_default=""),
        sa.Column("fetched_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("user_id", "term", name="uq_term_knowledge_term"),
    )
    op.create_index("ix_term_knowledge_user_id", "term_knowledge", ["user_id"])
    op.create_index("ix_term_knowledge_expires_at", "term_knowledge", ["expires_at"])


def downgrade() -> None:
    op.drop_index("ix_term_knowledge_expires_at", table_name="term_knowledge")
    op.drop_index("ix_term_knowledge_user_id", table_name="term_knowledge")
    op.drop_table("term_knowledge")
