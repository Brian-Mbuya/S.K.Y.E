"""recommendations.withheld_action: the control group says what it controlled for

Revision ID: 0028_holdout
Revises: 0027_command_jobs
Create Date: 2026-09-15

Phase 7E.1. The intervention policy now withholds a fixed fraction of the nudges
the gates approved, so that "did the study block happen?" can be observed
without a nudge in front of it. Such a row is logged as DO_NOTHING with
`suppressed_by = 'holdout'` and a real propensity — and this column records the
action that was withheld, because a silence that does not say what it was
silent *about* cannot be compared with anything.

`propensity` already existed (0026). It stops being constant with this change:
1 - rate on a delivered row, rate on a withheld one, 1.0 when the rules alone
decided. `policy_version` moves to `rules-v2` so an analysis knows which rows
had a control.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0028_holdout"
down_revision = "0027_command_jobs"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "recommendations",
        sa.Column("withheld_action", sa.String(48), nullable=True),
    )


def downgrade() -> None:
    op.drop_column("recommendations", "withheld_action")
