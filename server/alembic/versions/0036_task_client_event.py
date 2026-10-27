"""tasks.client_event_id: a task created on the phone, retried, is one task

Revision ID: 0036_task_client_event
Revises: 0035_phone_readings
Create Date: 2026-10-27

The phone's outbox retries a task create after a timeout the Dell may already have committed. Tasks
were matched by their words for a week instead, which also merged two real tasks that share a title
("Buy milk" twice). A create from the phone now carries its outbox event id (CLAUDE.md
non-negotiable 6). Null for tasks made before this, or by the Dell itself.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0036_task_client_event"
down_revision = "0035_phone_readings"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("tasks", sa.Column("client_event_id", sa.String(80), nullable=True))
    op.create_unique_constraint("uq_tasks_client_event", "tasks", ["user_id", "client_event_id"])


def downgrade() -> None:
    op.drop_constraint("uq_tasks_client_event", "tasks", type_="unique")
    op.drop_column("tasks", "client_event_id")
