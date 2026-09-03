"""initial empty migration

Establishes the Alembic baseline. No tables are created in M0 — schema arrives
in later milestones.

Revision ID: 0001_initial_empty
Revises:
Create Date: 2026-09-03
"""

from collections.abc import Sequence

# revision identifiers, used by Alembic.
revision: str = "0001_initial_empty"
down_revision: str | None = None
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    pass


def downgrade() -> None:
    pass
