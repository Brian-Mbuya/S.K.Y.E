"""capability_states: whether a capability works now, not just whether it exists

Revision ID: 0023_cap_state
Revises: 0022_self
Create Date: 2026-09-08

``capabilities`` (0022) is structural — the tool is wired up. That is a
different claim from being able to act. A notification tool can be registered
while the Android listener permission is revoked, the phone has not checked in
for a week, or the Dell is unreachable; "I have notification capability" is then
true and read by the user as "I will wake you up", which is false.

Append-only, because the previous state is the answer to "why didn't you remind
me on Tuesday?". Observations come from server probes and from the phone — the
only thing that can see a revoked permission — and never from the model.

Anything never observed stays ``unknown``, which is never reported as working.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0023_cap_state"
down_revision = "0022_self"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "capability_states",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column(
            "capability_id",
            sa.String(36),
            sa.ForeignKey("capabilities.id", ondelete="CASCADE"),
            nullable=False,
            index=True,
        ),
        sa.Column("status", sa.String(16), nullable=False, server_default="unknown", index=True),
        sa.Column("reason", sa.Text(), nullable=True),
        sa.Column("observed_by", sa.String(16), nullable=False, server_default="server"),
        sa.Column(
            "observed_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
        sa.Column("deployment_id", sa.String(36), nullable=True, index=True),
    )


def downgrade() -> None:
    op.drop_table("capability_states")
