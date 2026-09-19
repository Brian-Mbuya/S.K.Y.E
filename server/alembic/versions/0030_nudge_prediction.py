"""recommendations.prediction_id: every nudge carries the prediction made about it

Revision ID: 0030_nudge_prediction
Revises: 0029_reminder_client_event
Create Date: 2026-09-19

Ambient pivot. The River predictor (7E) had one target, departure, and no
data. Every nudge the gates approve — spoken or withheld by the holdout — now
gets a shadow prediction of whether it will be acted on, and the user's
response becomes that prediction's outcome. This column is the link; without
it a prediction and its outcome could never meet.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0030_nudge_prediction"
down_revision = "0029_reminder_client_event"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("recommendations", sa.Column("prediction_id", sa.String(36), nullable=True))


def downgrade() -> None:
    op.drop_column("recommendations", "prediction_id")
