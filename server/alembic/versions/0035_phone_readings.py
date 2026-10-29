"""phone_readings: the phone model's labels, checked by the P4 (the teacher, 15 Oct)

Revision ID: 0035_phone_readings
Revises: 0034_knowledge_records
Create Date: 2026-10-15
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0035_phone_readings"
down_revision = "0034_knowledge_records"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "phone_readings",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("line_id", sa.String(40), nullable=False),
        sa.Column("conversation", sa.String(120), nullable=False),
        sa.Column("is_group", sa.Boolean(), nullable=False, server_default=sa.true()),
        sa.Column("sender", sa.String(80), nullable=True),
        sa.Column("text", sa.String(1200), nullable=False),
        sa.Column("said_at", sa.String(40), nullable=False),
        sa.Column("phone_kind", sa.String(16), nullable=False),
        sa.Column(
            "received_at", sa.DateTime(timezone=True), nullable=False, server_default=sa.func.now()
        ),
        sa.Column("checked_at", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.Column("teacher_kind", sa.String(16), nullable=True),
        sa.Column("teacher_confidence", sa.Float(), nullable=True),
        sa.Column("lesson", sa.Boolean(), nullable=False, server_default=sa.false(), index=True),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.UniqueConstraint("user_id", "line_id", name="uq_phone_reading_line"),
    )


def downgrade() -> None:
    op.drop_table("phone_readings")
