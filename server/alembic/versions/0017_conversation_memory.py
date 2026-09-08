"""persistent conversation memory: working state, summaries, turn status

Revision ID: 0017_memory
Revises: 0016_chunks
Create Date: 2026-09-08

Jarvis remembered the semester but forgot the conversation. Defining a batch of
work, doing half of it, and then saying "continue" left it asking for the
definitions again — because everything about the current task lived in the
model's context window and died with it.

Four separate kinds of memory, kept distinct because they have different
lifetimes and different failure modes:

* **academic** — units, timetable, deadlines (already persisted)
* **conversation** — what was said (messages, already persisted; summarised here)
* **working** — what we are doing right now, stored *structurally* rather than
  as prose, because an LLM summary is the wrong place for "next: a166-a168"
* **retrieval** — document chunks (already persisted)
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0017_memory"
down_revision: str | None = "0016_chunks"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    # --- conversations get an identity of their own ---
    # `title` already exists; only the lifecycle columns are new.
    op.add_column(
        "conversations", sa.Column("updated_at", sa.DateTime(timezone=True), nullable=True)
    )
    op.add_column(
        "conversations", sa.Column("archived_at", sa.DateTime(timezone=True), nullable=True)
    )
    op.execute("UPDATE conversations SET updated_at = started_at WHERE updated_at IS NULL")

    # --- a turn can fail without losing the user's message ---
    op.add_column(
        "messages", sa.Column("status", sa.String(16), nullable=False, server_default="complete")
    )
    op.add_column("messages", sa.Column("error", sa.Text(), nullable=True))
    op.add_column("messages", sa.Column("request_id", sa.String(32), nullable=True))
    op.create_index("ix_messages_request_id", "messages", ["request_id"])

    # --- working memory: the current task, stored structurally ---
    op.create_table(
        "conversation_working_memory",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column(
            "conversation_id",
            sa.String(36),
            sa.ForeignKey("conversations.id", ondelete="CASCADE"),
            nullable=False,
            unique=True,
        ),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column("current_objective", sa.Text(), nullable=True),
        sa.Column("active_workflow", sa.String(200), nullable=True),
        sa.Column("current_step", sa.String(500), nullable=True),
        sa.Column("last_completed_step", sa.String(500), nullable=True),
        sa.Column("next_expected_step", sa.String(500), nullable=True),
        # Identifiers the conversation is working on: case ids, document ids,
        # unit codes. Structural, so "continue" can be resolved without asking
        # a model to remember.
        sa.Column("entities", sa.JSON(), nullable=False, server_default="{}"),
        sa.Column("constraints", sa.JSON(), nullable=False, server_default="[]"),
        sa.Column("referenced_documents", sa.JSON(), nullable=False, server_default="[]"),
        sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
    )
    op.create_index("ix_working_memory_user_id", "conversation_working_memory", ["user_id"])

    # --- a compact summary of everything older than the raw window ---
    op.create_table(
        "conversation_summary",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column(
            "conversation_id",
            sa.String(36),
            sa.ForeignKey("conversations.id", ondelete="CASCADE"),
            nullable=False,
            unique=True,
        ),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column("summary", sa.Text(), nullable=False, server_default=""),
        # How far the summary covers, so summarising resumes rather than
        # re-reading the whole conversation each time.
        sa.Column("covered_through_message_id", sa.String(36), nullable=True),
        sa.Column("message_count", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
    )
    op.create_index("ix_summary_user_id", "conversation_summary", ["user_id"])


def downgrade() -> None:
    op.drop_index("ix_summary_user_id", table_name="conversation_summary")
    op.drop_table("conversation_summary")
    op.drop_index("ix_working_memory_user_id", table_name="conversation_working_memory")
    op.drop_table("conversation_working_memory")

    op.drop_index("ix_messages_request_id", table_name="messages")
    op.drop_column("messages", "request_id")
    op.drop_column("messages", "error")
    op.drop_column("messages", "status")

    op.drop_column("conversations", "archived_at")
    op.drop_column("conversations", "updated_at")
