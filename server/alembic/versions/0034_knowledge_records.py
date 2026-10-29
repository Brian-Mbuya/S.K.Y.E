"""knowledge_records and week_reflections: what the P4 proposes Skye learn, and his weeks read

Revision ID: 0034_knowledge_records
Revises: 0033_day_digests
Create Date: 2026-10-14

Brief v2, milestone 3. A record is a hypothesis about one of the phone's open keys with the lines it
rests on; only his answer confirms or rejects it, and past its review date it steers nothing. Not
the Phase 7C claims: those are facts recall answers from. A week row marks a Sunday reading done.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0034_knowledge_records"
down_revision = "0033_day_digests"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "knowledge_records",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("source", sa.String(40), nullable=False, index=True),
        sa.Column("key", sa.String(80), nullable=False, index=True),
        sa.Column("kind", sa.String(16), nullable=False, server_default="preference"),
        sa.Column("claim", sa.String(300), nullable=False),
        sa.Column("value", sa.String(60), nullable=True),
        sa.Column("evidence", sa.JSON(), nullable=False, server_default="[]"),
        sa.Column("digest_ids", sa.JSON(), nullable=False, server_default="[]"),
        sa.Column("status", sa.String(16), nullable=False, server_default="proposed", index=True),
        sa.Column("model", sa.String(255), nullable=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()
        ),
        sa.Column("updated_at", sa.DateTime(timezone=True), nullable=False, index=True),
        sa.Column("review_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("answered_at", sa.DateTime(timezone=True), nullable=True),
        sa.UniqueConstraint("user_id", "source", "key", name="uq_knowledge_record_source_key"),
    )
    op.create_table(
        "week_reflections",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("week_start", sa.Date(), nullable=False, index=True),
        sa.Column("processed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("result", sa.JSON(), nullable=True),
        sa.Column("model", sa.String(255), nullable=True),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("error", sa.String(500), nullable=True),
        sa.UniqueConstraint("user_id", "week_start", name="uq_week_reflection_user"),
    )


def downgrade() -> None:
    op.drop_table("week_reflections")
    op.drop_table("knowledge_records")
