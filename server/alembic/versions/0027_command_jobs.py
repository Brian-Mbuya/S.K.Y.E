"""command_jobs and job_side_effects: work that outlives its request

Revision ID: 0027_command_jobs
Revises: 0026_learning
Create Date: 2026-09-09

ADR 0009. A chat turn must finish before the client gives up, so work that
legitimately takes minutes had nowhere to live: it hit the timeout, threw away
everything it had already done, and told the user to try again.

Two tables, and the second is the one that makes the first honest.

`command_jobs` is the durable unit of work. It is written *before* any material
work begins, which is what allows an acknowledgement to be truthful rather than
optimistic — "I have queued this" is only sayable if a row exists. `checkpoint`
holds the conversation as of the last completed step, so a resume continues
instead of restarting, and `lease_expires_at` is how a job orphaned by a crash
gets picked up again rather than sitting in RUNNING for ever.

`job_side_effects` is unique on (job_id, idempotency_key). Restart, retry and
resume are all extremely good at violating "do not repeat a completed side
effect" when it is only a property of control flow; the constraint makes it a
property of the schema. It generalises the rule `ingestion_jobs` has followed
since Phase 4 — retrying a stage must not duplicate its effects.

No broker, no queue service, no new runtime (N8). The claim is a guarded UPDATE
on this table and the worker is the scheduler that already runs the reminder
tick.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0027_command_jobs"
down_revision = "0026_learning"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "command_jobs",
        sa.Column("id", sa.String(length=36), primary_key=True),
        sa.Column("user_id", sa.String(length=255), nullable=False, index=True),
        sa.Column("conversation_id", sa.String(length=36), nullable=False, index=True),
        sa.Column("message_id", sa.String(length=36), nullable=True),
        sa.Column("request", sa.Text(), nullable=False),
        sa.Column("state", sa.String(length=32), nullable=False, server_default="QUEUED"),
        sa.Column("lane", sa.String(length=24), nullable=False, server_default="durable"),
        sa.Column("lane_reason", sa.String(length=255), nullable=False, server_default=""),
        sa.Column("reasoning_role", sa.String(length=24), nullable=False, server_default="default"),
        sa.Column("plan", sa.JSON(), nullable=False, server_default="[]"),
        sa.Column("current_step", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("completed_steps", sa.JSON(), nullable=False, server_default="[]"),
        sa.Column("checkpoint", sa.JSON(), nullable=False, server_default="{}"),
        sa.Column("progress", sa.JSON(), nullable=False, server_default="[]"),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("max_attempts", sa.Integer(), nullable=False, server_default="3"),
        sa.Column("lease_expires_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("deadline_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("pending_action_id", sa.String(length=36), nullable=True),
        sa.Column("failure_step", sa.String(length=255), nullable=True),
        sa.Column("failure_reason", sa.Text(), nullable=True),
        sa.Column("result", sa.Text(), nullable=True),
        sa.Column("delivered", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("delivery_attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("delivery_error", sa.Text(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("started_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("finished_at", sa.DateTime(timezone=True), nullable=True),
    )
    # The claim query orders by creation within a state, and the reclaim query
    # looks for RUNNING rows whose lease has expired. Both are on every tick.
    op.create_index("ix_command_jobs_state", "command_jobs", ["state"])
    op.create_index("ix_command_jobs_lease", "command_jobs", ["lease_expires_at"])
    op.create_index("ix_command_jobs_delivered", "command_jobs", ["delivered"])
    op.create_index("ix_command_jobs_pending", "command_jobs", ["pending_action_id"])

    op.create_table(
        "job_side_effects",
        sa.Column("id", sa.String(length=36), primary_key=True),
        sa.Column(
            "job_id",
            sa.String(length=36),
            sa.ForeignKey("command_jobs.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        ),
        sa.Column("idempotency_key", sa.String(length=128), nullable=False),
        sa.Column("tool", sa.String(length=255), nullable=False),
        sa.Column("step", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("status", sa.String(length=32), nullable=False, server_default="ok"),
        sa.Column("result", sa.JSON(), nullable=False, server_default="{}"),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("job_id", "idempotency_key", name="uq_job_effect_key"),
    )


def downgrade() -> None:
    op.drop_table("job_side_effects")
    op.drop_index("ix_command_jobs_pending", table_name="command_jobs")
    op.drop_index("ix_command_jobs_delivered", table_name="command_jobs")
    op.drop_index("ix_command_jobs_lease", table_name="command_jobs")
    op.drop_index("ix_command_jobs_state", table_name="command_jobs")
    op.drop_table("command_jobs")
