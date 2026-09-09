"""context events, consent, and snapshots

Revision ID: 0025_context
Revises: 0024_claims
Create Date: 2026-09-08

Phase 7D. The phone is the sensor computer and the privacy boundary; the server
is the long-term reasoning computer. The device may send derived values —
`social_screen_minutes_30m = 22`, `place = CAMPUS` — and never the coordinates,
notification text or message bodies they came from.

That is enforced in `app/context/policy.py` at the moment an event arrives, not
described in a document. There is deliberately no `upload_mode` that permits raw
content: the value does not exist, so no call site can select it and no bug can
enable it. A payload carrying a forbidden key is refused whole rather than
stripped — stripping teaches the client that sending it is fine, and hides the
collector bug that sent it.

`context_events` is idempotent on `event_id` (N6) because the phone drains an
append-only outbox over a link that drops; the same event arriving twice is
ordinary, and a duplicate must never double a screen-time total.

`expires_at` is stamped from the consent row's retention at write time, so
changing consent later cannot retroactively extend how long something is kept.
"""

from __future__ import annotations

import sqlalchemy as sa

from alembic import op

revision = "0025_context"
down_revision = "0024_claims"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.create_table(
        "sensor_consent",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column("source", sa.String(32), nullable=False, index=True),
        sa.Column("enabled", sa.Boolean(), nullable=False, server_default=sa.false(), index=True),
        sa.Column("purpose", sa.String(255), nullable=False, server_default=""),
        # features_only | none. There is no "raw".
        sa.Column("upload_mode", sa.String(16), nullable=False, server_default="features_only"),
        sa.Column("on_device_retention_hours", sa.Integer(), nullable=False, server_default="24"),
        sa.Column("server_retention_days", sa.Integer(), nullable=False, server_default="90"),
        sa.Column("package_allowlist", sa.JSON(), nullable=True),
        sa.Column("policy_version", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("granted_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("revoked_at", sa.DateTime(timezone=True), nullable=True),
        sa.Column("updated_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("user_id", "source", name="uq_sensor_consent_user_source"),
    )

    op.create_table(
        "context_events",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        # Client-generated and stable across retries: the idempotency key (N6).
        sa.Column("event_id", sa.String(64), nullable=False, index=True),
        sa.Column("device_id", sa.String(64), nullable=False, server_default=""),
        sa.Column("source", sa.String(32), nullable=False, index=True),
        sa.Column("type", sa.String(48), nullable=False, index=True),
        sa.Column("occurred_at", sa.DateTime(timezone=True), nullable=False, index=True),
        sa.Column("received_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.Column(
            "privacy_class", sa.String(16), nullable=False, server_default="behavioural", index=True
        ),
        sa.Column("features", sa.JSON(), nullable=True),
        sa.Column("schema_version", sa.Integer(), nullable=False, server_default="1"),
        sa.Column("expires_at", sa.DateTime(timezone=True), nullable=True, index=True),
        sa.UniqueConstraint("user_id", "event_id", name="uq_context_event_user_event"),
    )

    op.create_table(
        "context_snapshots",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False, index=True),
        sa.Column(
            "computed_at", sa.DateTime(timezone=True), server_default=sa.func.now(), index=True
        ),
        sa.Column("features", sa.JSON(), nullable=True),
        sa.Column("newest_event_at", sa.DateTime(timezone=True), nullable=True),
    )


def downgrade() -> None:
    op.drop_table("context_snapshots")
    op.drop_table("context_events")
    op.drop_table("sensor_consent")
