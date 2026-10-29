"""day_digests: his days queued for the P4, and the reflect role

Revision ID: 0033_day_digests
Revises: 0032_message_vectors
Create Date: 2026-10-14

Brief v2, milestone 1 (durable reflection). The phone queues each finished day through the
outbox; the Dell stores it here and a resumable job reads the backlog on start and every six
hours. The ``reflect`` role starts as a copy of ``default`` (his answer: one model for every P4
role), with a longer timeout, so no model string is written here or in Python.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0033_day_digests"
down_revision = "0032_message_vectors"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "day_digests",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("digest_id", sa.String(40), nullable=False),
        sa.Column("day", sa.Date(), nullable=False, index=True),
        sa.Column("payload", sa.JSON(), nullable=False, server_default="{}"),
        sa.Column(
            "received_at",
            sa.DateTime(timezone=True),
            nullable=False,
            server_default=sa.func.now(),
        ),
        sa.Column("processed_at", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.Column("result", sa.JSON(), nullable=True),
        sa.Column("model", sa.String(255), nullable=True),
        sa.Column("attempts", sa.Integer(), nullable=False, server_default="0"),
        sa.Column("error", sa.String(500), nullable=True),
        sa.UniqueConstraint("user_id", "digest_id", name="uq_day_digest_user_id"),
    )
    op.execute(
        "INSERT INTO models (role, model_string, params, notes, updated_at) "
        "SELECT 'reflect', model_string, (params::jsonb || '{\"timeout\": 600}'::jsonb)::json, "
        "'reflection: a copy of default (one model for every P4 role)', now() "
        "FROM models WHERE role = 'default' "
        "AND NOT EXISTS (SELECT 1 FROM models WHERE role = 'reflect')"
    )


def downgrade() -> None:
    op.execute("DELETE FROM models WHERE role = 'reflect'")
    op.drop_table("day_digests")
