"""temporal claims: entities, validity in world time, and claim relations

Revision ID: 0024_claims
Revises: 0023_cap_state
Create Date: 2026-09-08

Phase 7C.2. JarvisMemEval's 7B baseline found the limitation precisely: memory
can *represent* supersession, but no production reader can *reconstruct prior
truth*. historical_reach was 0% and false_memory_rate was 0%, which are the same
fact from both sides — every reader filtered `valid_to IS NULL`, so the system
was safe by being forgetful.

This gives back historical reach without the temporal confusion, and the shape
of the schema is what does it.

Four different times, because conflating any two produces a confident wrong
answer. `recorded_at` is when Jarvis wrote it down; `asserted_at` is when the
user said it; `valid_from`/`valid_to` are when the fact was true **in the
world**. "I stopped going to the gym in August", said on 1 September, is
recorded in September and valid from August — and a system that stores only
record time answers "when Jarvis heard about it" while appearing to answer "when
it was true".

Precision is stored beside the bound, so "sometime in August" is not silently
sharpened into midnight on the 1st. Invented precision is indistinguishable from
knowledge at query time.

Supersession is not the only relation two statements can have. A claim carries a
strength derived from 7B's provenance — stated (3) beats extracted (2) beats
derived (1) — so a lecturer's confirmation retires an earlier hedge because it
is better evidence, not because it arrived later. The reverse leaves the
confirmation standing and marks the hedge `disputed`, which is an honest third
state rather than pretending the newest claim won.

Text and provenance are not duplicated: `claims.memory_id` points at the row
that already holds both, so a claim is the temporal and relational layer over an
existing memory rather than a second copy of it. (This is also why there is no
`claim_sources` table: provenance already hangs off the memory through
`memory_sources`, and a second independent source becomes a `confirms` relation.
A table with no writer is worse than no table.)
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0024_claims"
down_revision = "0023_cap_state"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "entities",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("kind", sa.String(32), nullable=False, server_default="thing", index=True),
        sa.Column("canonical_name", sa.String(255), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
        sa.UniqueConstraint("user_id", "kind", "canonical_name", name="uq_entity_user_kind_name"),
    )

    op.create_table(
        "entity_aliases",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "entity_id",
            sa.String(36),
            sa.ForeignKey("entities.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        ),
        sa.Column("alias", sa.String(255), nullable=False),
        sa.Column("origin", sa.String(16), nullable=False, server_default="stated"),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("user_id", "alias", name="uq_entity_alias_user_alias"),
    )

    op.create_table(
        "claims",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "memory_id",
            sa.String(36),
            sa.ForeignKey("memories.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        ),
        sa.Column("subject_entity_id", sa.String(36), nullable=True, index=True),
        sa.Column("subject_text", sa.String(255), nullable=True),
        sa.Column("predicate", sa.String(128), nullable=True, index=True),
        sa.Column("object_entity_id", sa.String(36), nullable=True, index=True),
        sa.Column("object_text", sa.String(500), nullable=True),
        sa.Column("confidence", sa.Float(), nullable=False, server_default="1.0"),
        # 3 stated / 2 extracted / 1 derived, from the 7B provenance relation.
        sa.Column("strength", sa.SmallInteger(), nullable=False, server_default="2", index=True),
        # The four times. Record time and world time are not the same thing.
        sa.Column(
            "recorded_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
        sa.Column("asserted_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("valid_from", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.Column("valid_to", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.Column("valid_from_precision", sa.String(16), nullable=False, server_default="exact"),
        sa.Column("valid_to_precision", sa.String(16), nullable=False, server_default="exact"),
        sa.Column("status", sa.String(16), nullable=False, server_default="active", index=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column("deleted_at", sa.DateTime(timezone=True), nullable=True),
    )

    op.create_table(
        "claim_relations",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "claim_id",
            sa.String(36),
            sa.ForeignKey("claims.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        ),
        sa.Column(
            "related_claim_id",
            sa.String(36),
            sa.ForeignKey("claims.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        ),
        # supersedes | contradicts | clarifies | confirms
        sa.Column("relation", sa.String(16), nullable=False, index=True),
        sa.Column("reason", sa.Text(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("claim_id", "related_claim_id", "relation", name="uq_claim_relation"),
    )


def downgrade() -> None:
    op.drop_table("claim_relations")
    op.drop_table("claims")
    op.drop_table("entity_aliases")
    op.drop_table("entities")
