"""FSRS review states (M7 spaced repetition)

Revision ID: 0010_review_states
Revises: 0009_attempts
Create Date: 2026-09-05
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0010_review_states"
down_revision: str | None = "0009_attempts"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "review_states",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column(
            "question_id",
            sa.String(36),
            sa.ForeignKey("questions.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("due_at", sa.DateTime(timezone=True), nullable=False),
        sa.Column("stability", sa.Float(), nullable=False, server_default="0"),
        sa.Column("difficulty", sa.Float(), nullable=False, server_default="0"),
        sa.Column("reps", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("card_json", sa.Text(), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("user_id", "question_id", name="uq_review_states_user_question"),
    )
    op.create_index("ix_review_states_user_id", "review_states", ["user_id"])
    op.create_index("ix_review_states_question_id", "review_states", ["question_id"])
    op.create_index("ix_review_states_due_at", "review_states", ["due_at"])


def downgrade() -> None:
    op.drop_index("ix_review_states_due_at", table_name="review_states")
    op.drop_index("ix_review_states_question_id", table_name="review_states")
    op.drop_index("ix_review_states_user_id", table_name="review_states")
    op.drop_table("review_states")
