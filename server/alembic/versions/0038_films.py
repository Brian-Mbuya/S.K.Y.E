"""film_titles, film_feedback: films and series from IMDb's data, the P4's reading, his verdicts (2026-11-04)

Revision ID: 0038_films
Revises: 0037_term_knowledge
Create Date: 2026-11-04

Brian: "each week it searches for interesting movies, prepares them then … sorts them to how i might like them".
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0038_films"
down_revision = "0037_term_knowledge"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "film_titles",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column("imdb_id", sa.String(16), nullable=False),
        sa.Column("kind", sa.String(10), nullable=False),
        sa.Column("title", sa.String(200), nullable=False),
        sa.Column("norm", sa.String(200), nullable=False),
        sa.Column("year", sa.Integer(), nullable=True),
        sa.Column("runtime_min", sa.Integer(), nullable=True),
        sa.Column("genres", sa.String(100), nullable=False, server_default=""),
        sa.Column("rating", sa.Float(), nullable=False),
        sa.Column("votes", sa.Integer(), nullable=False),
        sa.Column("traits", sa.JSON(), nullable=True),
        sa.Column("tone", sa.String(10), nullable=True),
        sa.Column("pitch", sa.String(300), nullable=True),
        sa.Column("source", sa.String(300), nullable=True),
        sa.Column("judged_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("judge_tries", sa.Integer(), nullable=False, server_default="0"),
        sa.UniqueConstraint("user_id", "imdb_id", name="uq_film_titles_imdb"),
    )
    op.create_index("ix_film_titles_user_id", "film_titles", ["user_id"])
    op.create_index("ix_film_titles_norm", "film_titles", ["norm"])
    op.create_index("ix_film_titles_judged_at", "film_titles", ["judged_at"])
    op.create_table(
        "film_feedback",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column("event_id", sa.String(64), nullable=False),
        sa.Column("imdb_id", sa.String(16), nullable=False),
        sa.Column("verdict", sa.String(10), nullable=False),
        sa.Column("mood", sa.String(20), nullable=True),
        sa.Column("at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("user_id", "event_id", name="uq_film_feedback_event"),
    )
    op.create_index("ix_film_feedback_user_id", "film_feedback", ["user_id"])


def downgrade() -> None:
    op.drop_index("ix_film_feedback_user_id", table_name="film_feedback")
    op.drop_table("film_feedback")
    op.drop_index("ix_film_titles_judged_at", table_name="film_titles")
    op.drop_index("ix_film_titles_norm", table_name="film_titles")
    op.drop_index("ix_film_titles_user_id", table_name="film_titles")
    op.drop_table("film_titles")
