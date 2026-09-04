"""v3 brain: models config table (+ seed) and embedding_model provenance

Revision ID: 0005_v3_brain
Revises: 0004_reminders
Create Date: 2026-09-04
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0005_v3_brain"
down_revision: str | None = "0004_reminders"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None

# Seed lives ONLY here (and in tests). Model strings never appear in app/ code.
_SEED = [
    ("default", "gemini/gemini-3.8-flash", "$0.75/$3.75 (intro to 2026-12-31)"),
    ("cheap", "gemini/gemini-3.1-flash-lite", "$0.25/$1.50"),
    ("extraction", "gemini/gemini-3.1-flash-lite", "classification, tagging"),
    ("multimodal_ocr", "gemini/gemini-3.8-flash", "handwriting / photographed pages"),
]


def upgrade() -> None:
    op.create_table(
        "models",
        sa.Column("role", sa.String(64), primary_key=True),
        sa.Column("model_string", sa.String(255), nullable=False),
        sa.Column("params", sa.JSON(), nullable=False, server_default=sa.text("'{}'")),
        sa.Column("notes", sa.Text(), nullable=True),
        sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
    )
    # Literal INSERT (not bulk_insert) so `alembic upgrade --sql` can render it.
    values = ", ".join(
        f"('{role}', '{model_string}', '{{}}', '{notes}')" for role, model_string, notes in _SEED
    )
    op.execute(f"INSERT INTO models (role, model_string, params, notes) VALUES {values}")

    op.add_column("notes", sa.Column("embedding_model", sa.String(128), nullable=True))
    op.add_column("memories", sa.Column("embedding_model", sa.String(128), nullable=True))


def downgrade() -> None:
    op.drop_column("memories", "embedding_model")
    op.drop_column("notes", "embedding_model")
    op.drop_table("models")
