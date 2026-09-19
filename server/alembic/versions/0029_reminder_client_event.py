"""reminders.client_event_id: a capture retried is one reminder

Revision ID: 0029_reminder_client_event
Revises: 0028_holdout
Create Date: 2026-09-19

Ambient pivot, phase 2. Until now nothing but the model could create a
reminder; the phone gets a write path, and a write that originates from the
phone must be idempotent on a client-generated id (CLAUDE.md non-negotiable
6) — the outbox retries, and a retry that made a second reminder would fire
twice. Null for reminders Jarvis creates himself.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0029_reminder_client_event"
down_revision = "0028_holdout"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("reminders", sa.Column("client_event_id", sa.String(80), nullable=True))
    op.create_unique_constraint(
        "uq_reminders_client_event", "reminders", ["user_id", "client_event_id"]
    )


def downgrade() -> None:
    op.drop_constraint("uq_reminders_client_event", "reminders", type_="unique")
    op.drop_column("reminders", "client_event_id")
