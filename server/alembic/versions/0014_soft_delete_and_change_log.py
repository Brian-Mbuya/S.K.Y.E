"""soft deletion and a change log, so ordinary mistakes are undoable

Revision ID: 0014_undo
Revises: 0013_semester_setup
Create Date: 2026-09-08

Confirmation prompts were the wrong protection for routine edits: they made
every single-record change feel dangerous while doing nothing about the
mistakes people actually make. Reversibility is the better answer — a delete
hides the row, a change log records how to put it back, and the user gets an
Undo. Confirmation is then reserved for the genuinely high-impact cases.
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0014_undo"
down_revision: str | None = "0013_semester_setup"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

_SOFT_DELETE_TABLES = ("courses", "timetable_events", "assessments", "semesters")


def upgrade() -> None:
    for table in _SOFT_DELETE_TABLES:
        op.add_column(table, sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True))
        op.create_index(f"ix_{table}_deleted_at", table, ["deleted_at"])

    op.create_table(
        "change_log",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        # What happened, in the user's language: "Deleted COSC 473 (E-commerce)".
        sa.Column("summary", sa.String(500), nullable=False),
        sa.Column("action", sa.String(32), nullable=False),
        sa.Column("entity_type", sa.String(64), nullable=False),
        sa.Column("entity_id", sa.String(36), nullable=True),
        # Everything needed to reverse it. A delete stores the ids to restore;
        # an update stores the previous field values.
        sa.Column("inverse", sa.JSON(), nullable=False),
        # Where the change came from: chat, setup, or a document import.
        sa.Column("source", sa.String(32), nullable=False, server_default="chat"),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("undone_at", sa.DateTime(timezone=True), nullable=True),
    )
    op.create_index("ix_change_log_user_id", "change_log", ["user_id"])
    op.create_index("ix_change_log_created_at", "change_log", ["created_at"])

    # A soft-deleted unit must not keep holding its code: deleting COSC 473 and
    # adding it back is ordinary. Replace the plain unique constraint with one
    # that only applies to live rows.
    op.drop_constraint("uq_courses_user_code_semester", "courses", type_="unique")
    op.create_index(
        "uq_courses_user_code_semester",
        "courses",
        ["user_id", "code", "semester"],
        unique=True,
        postgresql_where=sa.text("deleted_at IS NULL"),
    )


def downgrade() -> None:
    op.drop_index("uq_courses_user_code_semester", table_name="courses")
    op.create_unique_constraint(
        "uq_courses_user_code_semester", "courses", ["user_id", "code", "semester"]
    )

    op.drop_index("ix_change_log_created_at", table_name="change_log")
    op.drop_index("ix_change_log_user_id", table_name="change_log")
    op.drop_table("change_log")

    for table in _SOFT_DELETE_TABLES:
        op.drop_index(f"ix_{table}_deleted_at", table_name=table)
        op.drop_column(table, "deleted_at")
