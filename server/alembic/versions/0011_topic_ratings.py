"""topic ratings (M9, gated Elo mastery)

Revision ID: 0011_topic_ratings
Revises: 0010_review_states
Create Date: 2026-09-05
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0011_topic_ratings"
down_revision: str | None = "0010_review_states"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "topic_ratings",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column(
            "topic_id",
            sa.String(36),
            sa.ForeignKey("topics.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("rating", sa.Float(), nullable=False, server_default="1500"),
        sa.Column("matches", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("user_id", "topic_id", name="uq_topic_ratings_user_topic"),
    )
    op.create_index("ix_topic_ratings_user_id", "topic_ratings", ["user_id"])
    op.create_index("ix_topic_ratings_topic_id", "topic_ratings", ["topic_id"])


def downgrade() -> None:
    op.drop_index("ix_topic_ratings_topic_id", table_name="topic_ratings")
    op.drop_index("ix_topic_ratings_user_id", table_name="topic_ratings")
    op.drop_table("topic_ratings")
