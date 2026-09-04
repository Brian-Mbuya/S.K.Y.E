"""academic core: courses, timetable, assessments, and topics

Revision ID: 0006_academic_core
Revises: 0005_v3_brain
Create Date: 2026-09-04
"""

from collections.abc import Sequence

import sqlalchemy as sa

from alembic import op

revision: str = "0006_academic_core"
down_revision: str | None = "0005_v3_brain"
branch_labels: str | Sequence[str] | None = None
depends_on: str | Sequence[str] | None = None


def upgrade() -> None:
    op.create_table(
        "courses",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column("code", sa.String(64), nullable=False),
        sa.Column("title", sa.String(500), nullable=False),
        sa.Column("semester", sa.String(128), nullable=False),
        sa.Column("credit_hours", sa.Float(), nullable=True),
        sa.Column("lecturer", sa.String(255), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.UniqueConstraint("user_id", "code", "semester", name="uq_courses_user_code_semester"),
    )
    op.create_index("ix_courses_user_id", "courses", ["user_id"])

    op.create_table(
        "timetable_events",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column(
            "course_id",
            sa.String(36),
            sa.ForeignKey("courses.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("weekday", sa.SmallInteger(), nullable=False),
        sa.Column("start_time", sa.Time(), nullable=False),
        sa.Column("end_time", sa.Time(), nullable=False),
        sa.Column("venue", sa.String(255), nullable=True),
        sa.Column("tz", sa.String(64), nullable=False, server_default="Africa/Nairobi"),
        sa.Column("client_event_id", sa.String(160), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.CheckConstraint("weekday >= 0 AND weekday <= 6", name="ck_timetable_weekday"),
        sa.CheckConstraint("end_time > start_time", name="ck_timetable_time_order"),
        sa.UniqueConstraint("user_id", "client_event_id", name="uq_timetable_user_client_event"),
    )
    op.create_index("ix_timetable_events_user_id", "timetable_events", ["user_id"])
    op.create_index("ix_timetable_events_course_id", "timetable_events", ["course_id"])

    op.create_table(
        "assessments",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column(
            "course_id",
            sa.String(36),
            sa.ForeignKey("courses.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column("kind", sa.String(128), nullable=False),
        sa.Column("weight", sa.Float(), nullable=False),
        sa.Column("assessment_date", sa.Date(), nullable=False),
        sa.Column("earned", sa.Float(), nullable=True),
        sa.Column("max_score", sa.Float(), nullable=True),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
        sa.CheckConstraint("weight > 0 AND weight <= 100", name="ck_assessment_weight"),
        sa.CheckConstraint("max_score IS NULL OR max_score > 0", name="ck_assessment_max_score"),
        sa.CheckConstraint("earned IS NULL OR earned >= 0", name="ck_assessment_earned"),
    )
    op.create_index("ix_assessments_user_id", "assessments", ["user_id"])
    op.create_index("ix_assessments_course_id", "assessments", ["course_id"])
    op.create_index("ix_assessments_assessment_date", "assessments", ["assessment_date"])

    op.create_table(
        "topics",
        sa.Column("id", sa.String(36), primary_key=True),
        sa.Column("user_id", sa.String(255), nullable=False),
        sa.Column(
            "course_id",
            sa.String(36),
            sa.ForeignKey("courses.id", ondelete="CASCADE"),
            nullable=False,
        ),
        sa.Column(
            "parent_id",
            sa.String(36),
            sa.ForeignKey("topics.id", ondelete="CASCADE"),
            nullable=True,
        ),
        sa.Column("name", sa.String(255), nullable=False),
        sa.Column("created_at", sa.DateTime(timezone=True), server_default=sa.func.now()),
    )
    op.create_index("ix_topics_user_id", "topics", ["user_id"])
    op.create_index("ix_topics_course_id", "topics", ["course_id"])


def downgrade() -> None:
    op.drop_index("ix_topics_course_id", table_name="topics")
    op.drop_index("ix_topics_user_id", table_name="topics")
    op.drop_table("topics")
    op.drop_index("ix_assessments_assessment_date", table_name="assessments")
    op.drop_index("ix_assessments_course_id", table_name="assessments")
    op.drop_index("ix_assessments_user_id", table_name="assessments")
    op.drop_table("assessments")
    op.drop_index("ix_timetable_events_course_id", table_name="timetable_events")
    op.drop_index("ix_timetable_events_user_id", table_name="timetable_events")
    op.drop_table("timetable_events")
    op.drop_index("ix_courses_user_id", table_name="courses")
    op.drop_table("courses")
