"""generated practice questions: nullable document_id + generated/difficulty

Revision ID: 0012_generated_questions
Revises: 0011_topic_ratings
Create Date: 2026-09-05
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0012_generated_questions"
down_revision: str | None = "0011_topic_ratings"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.alter_column("questions", "document_id", existing_type=sa.String(36), nullable=True)
    op.add_column(
        "questions",
        sa.Column("generated", sa.Boolean(), nullable=False, server_default=sa.text("false")),
    )
    op.add_column("questions", sa.Column("difficulty", sa.String(16), nullable=True))
    op.create_index("ix_questions_generated", "questions", ["generated"])


def downgrade() -> None:
    op.drop_index("ix_questions_generated", table_name="questions")
    op.drop_column("questions", "difficulty")
    op.drop_column("questions", "generated")
    op.alter_column("questions", "document_id", existing_type=sa.String(36), nullable=False)
