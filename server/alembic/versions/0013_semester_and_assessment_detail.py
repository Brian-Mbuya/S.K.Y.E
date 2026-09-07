"""semesters table, and the assessment fields manual entry needs

Revision ID: 0013_semester_setup
Revises: 0012_generated_questions
Create Date: 2026-09-07

Phase 2 of Jarvis School: the semester becomes a first-class row rather than a
free-text label repeated on every course, and an assessment gains the fields a
human actually types — a title, a due time, notes — with `weight` becoming
optional because it is often not known when the deadline is first recorded.
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0013_semester_setup"
down_revision: str | None = "0012_generated_questions"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "semesters",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column("label", sa.String(128), nullable=False),
        sa.Column("starts_on", sa.Date(), nullable=True),
        sa.Column("ends_on", sa.Date(), nullable=True),
        sa.Column("is_current", sa.Boolean(), nullable=False, server_default=sa.text("false")),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("user_id", "label", name="uq_semesters_user_label"),
    )
    op.create_index("ix_semesters_user_id", "semesters", ["user_id"])

    op.add_column("assessments", sa.Column("title", sa.String(500), nullable=True))
    op.add_column("assessments", sa.Column("due_time", sa.Time(), nullable=True))
    op.add_column("assessments", sa.Column("notes", sa.Text(), nullable=True))

    # Weight is often unknown when a deadline is first written down. Recording
    # the deadline must not be blocked on knowing what it is worth.
    with op.batch_alter_table("assessments") as batch:
        batch.alter_column("weight", existing_type=sa.Float(), nullable=True)
        batch.drop_constraint("ck_assessment_weight", type_="check")
        batch.create_check_constraint(
            "ck_assessment_weight", "weight IS NULL OR (weight > 0 AND weight <= 100)"
        )


def downgrade() -> None:
    with op.batch_alter_table("assessments") as batch:
        batch.drop_constraint("ck_assessment_weight", type_="check")
        batch.create_check_constraint("ck_assessment_weight", "weight > 0 AND weight <= 100")
        batch.alter_column("weight", existing_type=sa.Float(), nullable=False)

    op.drop_column("assessments", "notes")
    op.drop_column("assessments", "due_time")
    op.drop_column("assessments", "title")

    op.drop_index("ix_semesters_user_id", table_name="semesters")
    op.drop_table("semesters")
