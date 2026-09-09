"""self-knowledge and provenance: capabilities, system changes, deployments, memory sources

Revision ID: 0022_self
Revises: 0021_planner
Create Date: 2026-09-08

Phase 7B. Jarvis could already recall what *Brian* said (0021's predecessor,
``recall_conversations``) but not what *it* is or how it got that way. "What
version are you", "can you read my notifications", "what did I add to you
yesterday" were prompt-shaped questions with hallucinated answers.

None of these tables is written by the model. ``capabilities`` is synced from
the tool registry, ``system_changes`` is parsed from git, ``deployments`` is
written by whatever performed the deploy. An assistant that could edit its own
capability list could tell you it can do things it cannot.

``memory_sources`` is the provenance table. The important column in the memory
schema was never ``embedding`` — an embedding decides what gets retrieved,
provenance decides whether a claim can be defended. ``memories.source_message_id``
already held one originating turn; this generalises it to many sources with a
type and a relation, so "where did you get that?" resolves to rows rather than
to a plausible story.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0022_self"
down_revision = "0021_planner"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "memory_sources",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "memory_id",
            sa.String(36),
            sa.ForeignKey("memories.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        ),
        sa.Column("source_type", sa.String(32), nullable=False, index=True),
        sa.Column("source_id", sa.String(64), nullable=False),
        sa.Column("source_time", sa.DateTime(timezone=True), nullable=True),
        sa.Column("relation", sa.String(32), nullable=False, server_default="stated"),
        sa.Column("excerpt", sa.Text(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint(
            "memory_id", "source_type", "source_id", name="uq_memory_source_triple"
        ),
    )

    op.create_table(
        "capabilities",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("name", sa.String(128), nullable=False, index=True),
        sa.Column("kind", sa.String(32), nullable=False, server_default="tool"),
        sa.Column("description", sa.Text(), nullable=False, server_default=""),
        sa.Column("risk", sa.String(16), nullable=False, server_default="READ"),
        sa.Column("confirm_required", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("trusted_only", sa.Boolean(), nullable=False, server_default=sa.false()),
        sa.Column("first_seen_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("last_verified_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        # Soft-retired, not deleted: "could you do that in March?" keeps an answer.
        sa.Column("removed_at", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.UniqueConstraint("name", name="uq_capability_name"),
    )

    op.create_table(
        "system_changes",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("git_sha", sa.String(40), nullable=False, index=True),
        sa.Column("subject", sa.String(500), nullable=False),
        sa.Column("body", sa.Text(), nullable=True),
        sa.Column("author", sa.String(255), nullable=False, server_default=""),
        sa.Column("change_class", sa.String(32), nullable=False, server_default="app", index=True),
        # What ADR 0007's autonomy table would permit for this class. Recorded
        # per change so the policy can be audited against real history before
        # anything is allowed to merge itself.
        sa.Column("autonomy", sa.String(16), nullable=False, server_default="review"),
        sa.Column("files_changed", sa.JSON(), nullable=True),
        sa.Column("insertions", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("deletions", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("occurred_at", sa.DateTime(timezone=True), nullable=False, index=True),
        sa.Column("ingested_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deployment_id", sa.String(36), nullable=True, index=True),
        sa.UniqueConstraint("git_sha", name="uq_system_change_sha"),
    )

    op.create_table(
        "deployments",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("git_sha", sa.String(40), nullable=False, index=True),
        sa.Column("app_version", sa.String(32), nullable=False, server_default=""),
        sa.Column("artifact_digest", sa.String(128), nullable=True),
        sa.Column("health", sa.String(16), nullable=False, server_default="unknown", index=True),
        sa.Column("notes", sa.Text(), nullable=True),
        # The Dell is the only host and it is unreliable (N7). A deploy with no
        # recorded way back is a deploy that can end the assistant.
        sa.Column("rollback_target", sa.String(40), nullable=True),
        sa.Column(
            "promoted_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
    )


def downgrade() -> None:
    op.drop_table("deployments")
    op.drop_table("system_changes")
    op.drop_table("capabilities")
    op.drop_table("memory_sources")
