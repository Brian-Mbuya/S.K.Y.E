"""predictions and recommendations: learning from outcomes, including silence

Revision ID: 0026_learning
Revises: 0025_context
Create Date: 2026-09-09

Phase 7E. Two tables, and the second exists because of one decision.

`DO_NOTHING` is a first-class action and is logged like any other, with the gate
that suppressed it. A system that only records the times it spoke has no
evidence that silence was ever right, and would drift toward speaking more
because that is the only outcome it can see.

`propensity` is written even though the rules policy is deterministic (so it is
always 1.0). When a contextual bandit replaces the rules the log has to already
carry the column — a propensity nobody recorded at decision time cannot be
reconstructed afterwards, and without it the history is unusable for off-policy
evaluation.

`predictions` is shadow-only. The model predicts, the prediction is written
down, and the outcome is recorded when observed. Nothing it says reaches the
user until the calibration in `app/learning/predictor.py` says it beats the base
rate over enough observations.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0026_learning"
down_revision = "0025_context"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "predictions",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("target", sa.String(64), nullable=False, index=True),
        sa.Column("model_version", sa.String(32), nullable=False, server_default=""),
        sa.Column("features", sa.JSON(), nullable=True),
        sa.Column("predicted", sa.Float(), nullable=False, server_default="0"),
        sa.Column(
            "predicted_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
        # Null until observed. Never inferred after the fact.
        sa.Column("outcome", sa.Boolean(), nullable=True),
        sa.Column("observed_at", sa.DateTime(timezone=True), nullable=True),
    )

    op.create_table(
        "recommendations",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("policy_version", sa.String(32), nullable=False, index=True),
        sa.Column(
            "decided_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
        sa.Column("context", sa.JSON(), nullable=True),
        sa.Column("candidates", sa.JSON(), nullable=True),
        sa.Column("action", sa.String(48), nullable=False, index=True),
        sa.Column("propensity", sa.Float(), nullable=False, server_default="1"),
        sa.Column("reasons", sa.JSON(), nullable=True),
        # Which gate kept Jarvis quiet. Most rows will have one, and that is the
        # system working rather than failing.
        sa.Column("suppressed_by", sa.String(48), nullable=True, index=True),
        sa.Column("delivered", sa.Boolean(), nullable=False, server_default=sa.false(), index=True),
        sa.Column("response", sa.String(24), nullable=True, index=True),
        sa.Column("responded_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("objective_outcome", sa.JSON(), nullable=True),
        sa.Column("reward", sa.Float(), nullable=True),
    )


def downgrade() -> None:
    op.drop_table("recommendations")
    op.drop_table("predictions")
