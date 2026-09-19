"""daily_briefs: the one model job writes here, Today reads from here

Revision ID: 0031_daily_briefs
Revises: 0030_nudge_prediction
Create Date: 2026-09-19

Ambient pivot, phase 5. One row per day: the brief's text, the facts it was
written from, who wrote it (the model, or the plain fallback) and why the
model did not when it did not. Nothing interactive waits on this table.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0031_daily_briefs"
down_revision = "0030_nudge_prediction"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "daily_briefs",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("brief_date", sa.Date(), nullable=False, index=True),
        sa.Column("text", sa.Text(), nullable=False, server_default=""),
        sa.Column("inputs", sa.JSON(), nullable=False, server_default="{}"),
        sa.Column("model", sa.String(32), nullable=False, server_default="deterministic"),
        sa.Column("error", sa.String(500), nullable=True),
        sa.Column(
            "generated_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.UniqueConstraint("user_id", "brief_date", name="uq_daily_brief_user_day"),
    )


def downgrade() -> None:
    op.drop_table("daily_briefs")
