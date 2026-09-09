"""the deterministic planner: study tasks, topic state, plans, sessions, runs

Revision ID: 0021_planner
Revises: 0020_provenance
Create Date: 2026-09-08

Phase 7. The planner owns the clock; the LLM explains and decomposes but never
schedules, so every table here is written and read by deterministic code.

``planner_runs`` is the one that would be easy to skip and impossible to add
later. It records what the planner saw and every candidate's component scores —
including the candidates it did not schedule — from the first day it runs.
Learned per-user weights need that history, and history cannot be backfilled.

``study_sessions`` records skips as first-class outcomes. A skipped block raises
the topic's historical risk and lowers confidence in that hour; it is evidence
about the plan, not a mark against the user.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0021_planner"
down_revision = "0020_provenance"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "study_tasks",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        # Plain references: courses, topics and assessments are soft-deleted, so
        # a database CASCADE would only fire on a hard delete that must not
        # happen. Same convention as the rest of the academic layer.
        sa.Column("course_id", sa.String(36), nullable=True, index=True),
        sa.Column("topic_id", sa.String(36), nullable=True, index=True),
        sa.Column("assessment_id", sa.String(36), nullable=True, index=True),
        sa.Column("title", sa.String(500), nullable=False),
        sa.Column("kind", sa.String(32), nullable=False, server_default="revision"),
        sa.Column("estimated_minutes", sa.Integer(), nullable=False, server_default="60"),
        sa.Column("remaining_minutes", sa.Integer(), nullable=False, server_default="60"),
        sa.Column("due_at", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.Column("status", sa.String(16), nullable=False, server_default="open", index=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("completed_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.CheckConstraint("estimated_minutes > 0", name="ck_study_task_estimate"),
        sa.CheckConstraint("remaining_minutes >= 0", name="ck_study_task_remaining"),
    )

    op.create_table(
        "topic_state",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("topic_id", sa.String(36), nullable=False, index=True),
        sa.Column("course_id", sa.String(36), nullable=True, index=True),
        sa.Column("mastery", sa.Float(), nullable=False, server_default="0"),
        sa.Column("samples", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("historical_risk", sa.Float(), nullable=False, server_default="0"),
        sa.Column("planned_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("skipped_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("minutes_studied", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("last_studied_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("user_id", "topic_id", name="uq_topic_state_user_topic"),
    )

    op.create_table(
        "planner_runs",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("plan_date", sa.Date(), nullable=False, index=True),
        sa.Column("tz", sa.String(64), nullable=False, server_default="Africa/Nairobi"),
        sa.Column("weights_version", sa.String(32), nullable=False),
        sa.Column(
            "generated_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
        sa.Column("free_minutes", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("scheduled_minutes", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("candidate_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("scheduled_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("inputs", sa.JSON(), nullable=True),
        sa.Column("decisions", sa.JSON(), nullable=True),
    )

    op.create_table(
        "study_plan_items",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("planner_run_id", sa.String(36), nullable=True, index=True),
        sa.Column("plan_date", sa.Date(), nullable=False, index=True),
        sa.Column("task_id", sa.String(36), nullable=True, index=True),
        sa.Column("topic_id", sa.String(36), nullable=True),
        sa.Column("course_id", sa.String(36), nullable=True),
        sa.Column("kind", sa.String(32), nullable=False, server_default="revision"),
        sa.Column("title", sa.String(500), nullable=False),
        sa.Column("start_at", sa.DateTime(timezone=True), nullable=False, index=True),
        sa.Column("end_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("minutes", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("priority_score", sa.Float(), nullable=False, server_default="0"),
        sa.Column("reasons", sa.JSON(), nullable=True),
        sa.Column("components", sa.JSON(), nullable=True),
        sa.Column("locked", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("status", sa.String(16), nullable=False, server_default="planned", index=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.CheckConstraint("end_at > start_at", name="ck_plan_item_time_order"),
    )

    op.create_table(
        "study_sessions",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("plan_item_id", sa.String(36), nullable=True, index=True),
        sa.Column("task_id", sa.String(36), nullable=True, index=True),
        sa.Column("topic_id", sa.String(36), nullable=True, index=True),
        sa.Column("started_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("ended_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("planned_minutes", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("actual_minutes", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("difficulty", sa.SmallInteger(), nullable=True),
        sa.Column("reflection", sa.Text(), nullable=True),
        sa.Column("outcome", sa.String(16), nullable=False, server_default="completed", index=True),
        sa.Column(
            "created_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
    )


def downgrade() -> None:
    op.drop_table("study_sessions")
    op.drop_table("study_plan_items")
    op.drop_table("planner_runs")
    op.drop_table("topic_state")
    op.drop_table("study_tasks")
