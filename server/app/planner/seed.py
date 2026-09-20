"""Work the planner gives itself, from what it already knows.

A planner that only schedules tasks the owner typed in is a to-do list with
a clock. The academic layer already holds what needs doing: questions read
off past papers that nobody has confirmed yet — and until they are confirmed
nothing downstream (topic weights, reviews, the analytics) is allowed to use
them — and deadlines with a date and a weight. This module turns those into
open study tasks, deterministically and idempotently, before every plan is
built, so a day with four unread papers and a CAT in two weeks is never
"fully open".

Every seeded task is traceable: its kind names the rule that made it, it is
linked to the unit or the assessment it came from, and it is retired the
moment its reason is gone (the questions were verified; the deadline passed).
The owner's own tasks are never touched.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Assessment, Course, Question, StudyTask
from app.retrieval.scope import course_filter

VERIFY_KIND = "verify"
REVISION_KIND = "revision"

# Ten seconds a question, in one sitting no shorter than the planner's
# smallest block (it would drop anything under 25) and no longer than 45:
# the swipe deck, not a reading session.
SECONDS_PER_QUESTION = 10
VERIFY_MIN_MINUTES = 25
VERIFY_MAX_MINUTES = 45

# A deadline enters the plan this many days out, and the time it is given
# scales with its weight: a 30 % CAT is three hours of revision, an exam
# worth 70 % is capped at a week of evenings rather than a number nobody
# would schedule.
REVISION_HORIZON_DAYS = 21
MINUTES_PER_WEIGHT_POINT = 6
REVISION_MIN_MINUTES = 60
REVISION_MAX_MINUTES = 600


def verify_minutes(unverified: int) -> int:
    minutes = (unverified * SECONDS_PER_QUESTION + 59) // 60
    return max(VERIFY_MIN_MINUTES, min(VERIFY_MAX_MINUTES, minutes))


def revision_minutes(weight: float | None) -> int:
    if weight is None or weight <= 0:
        return REVISION_MIN_MINUTES
    minutes = int(weight * MINUTES_PER_WEIGHT_POINT)
    return max(REVISION_MIN_MINUTES, min(REVISION_MAX_MINUTES, minutes))


def verify_title(code: str, unverified: int) -> str:
    noun = "question" if unverified == 1 else "questions"
    return f"Verify {unverified} {noun} · {code}"


def revision_title(code: str, assessment: Assessment) -> str:
    kind = assessment.kind.upper() if assessment.kind.lower() == "cat" else assessment.kind.title()
    label = (assessment.title or "").strip()
    if label and label.lower() != assessment.kind.lower():
        return f"Revise {code} · {label}"
    return f"Revise {code} · {kind}"


async def _open_seeded(session: AsyncSession, user_id: str, kind: str) -> list[StudyTask]:
    return list(
        (
            await session.scalars(
                select(StudyTask).where(
                    StudyTask.user_id == user_id,
                    StudyTask.kind == kind,
                    StudyTask.status == "open",
                    StudyTask.deleted_at.is_(None),
                )
            )
        ).all()
    )


async def seed_verify_tasks(session: AsyncSession, user_id: str, *, now: datetime) -> int:
    """One open ``verify`` task per unit with unconfirmed questions.

    The count and the minutes track the backlog on every run; when the last
    question is confirmed the task completes itself. Returns how many tasks
    were created or changed.
    """
    counts = {
        course_id: int(n)
        for course_id, n in (
            await session.execute(
                select(Question.course_id, func.count(Question.id))
                .where(
                    Question.user_id == user_id,
                    Question.course_id.is_not(None),
                    Question.verified_by_user.is_(False),
                )
                .group_by(Question.course_id)
            )
        ).all()
        if course_id is not None
    }
    codes = {
        course.id: course.code
        for course in (
            await session.scalars(
                select(Course).where(
                    Course.user_id == user_id,
                    Course.deleted_at.is_(None),
                    Course.id.in_(list(counts) or [""]),
                    course_filter(),
                )
            )
        ).all()
    }
    open_tasks = {
        task.course_id: task for task in await _open_seeded(session, user_id, VERIFY_KIND)
    }

    changed = 0
    for course_id, unverified in counts.items():
        code = codes.get(course_id)
        if code is None:
            continue
        task = open_tasks.pop(course_id, None)
        title = verify_title(code, unverified)
        minutes = verify_minutes(unverified)
        if task is None:
            session.add(
                StudyTask(
                    user_id=user_id,
                    course_id=course_id,
                    title=title,
                    kind=VERIFY_KIND,
                    estimated_minutes=minutes,
                    remaining_minutes=minutes,
                )
            )
            changed += 1
        elif task.title != title or task.estimated_minutes != minutes:
            task.title = title
            # Remaining work follows the backlog, not the sessions logged: a
            # verify task is done when the questions are, not after N minutes.
            spent = task.estimated_minutes - task.remaining_minutes
            task.remaining_minutes = max(1, minutes - spent)
            task.estimated_minutes = minutes
            changed += 1
    # A unit whose questions are all confirmed no longer needs the task.
    for task in open_tasks.values():
        task.status = "done"
        task.completed_at = now
        task.remaining_minutes = 0
        changed += 1
    await session.flush()
    return changed


async def seed_revision_tasks(session: AsyncSession, user_id: str, *, now: datetime) -> int:
    """One open ``revision`` task per upcoming assessment that has none.

    A task the owner already linked to the deadline counts, whatever its
    kind. A deadline that has passed retires the task it seeded. Returns how
    many tasks were created or retired.
    """
    today = now.date()
    horizon = today + timedelta(days=REVISION_HORIZON_DAYS)
    assessments = list(
        (
            await session.scalars(
                select(Assessment).where(
                    Assessment.user_id == user_id,
                    Assessment.deleted_at.is_(None),
                    Assessment.assessment_date >= today,
                    Assessment.assessment_date <= horizon,
                )
            )
        ).all()
    )
    codes = {
        course.id: course.code
        for course in (
            await session.scalars(
                select(Course).where(
                    Course.user_id == user_id,
                    Course.deleted_at.is_(None),
                    Course.id.in_([a.course_id for a in assessments] or [""]),
                    course_filter(),
                )
            )
        ).all()
    }
    linked = {
        task.assessment_id
        for task in (
            await session.scalars(
                select(StudyTask).where(
                    StudyTask.user_id == user_id,
                    StudyTask.assessment_id.is_not(None),
                    StudyTask.status == "open",
                    StudyTask.deleted_at.is_(None),
                )
            )
        ).all()
    }

    changed = 0
    for assessment in assessments:
        code = codes.get(assessment.course_id)
        if code is None or assessment.id in linked:
            continue
        minutes = revision_minutes(assessment.weight)
        session.add(
            StudyTask(
                user_id=user_id,
                course_id=assessment.course_id,
                assessment_id=assessment.id,
                title=revision_title(code, assessment),
                kind=REVISION_KIND,
                estimated_minutes=minutes,
                remaining_minutes=minutes,
            )
        )
        changed += 1

    # Seeded revision that outlived its deadline: the owner's own tasks carry
    # a title they wrote, seeded ones carry the one above, so only those go.
    stale_ids = [
        assessment.id
        for assessment in (
            await session.scalars(
                select(Assessment).where(
                    Assessment.user_id == user_id,
                    Assessment.deleted_at.is_(None),
                    Assessment.assessment_date < today,
                )
            )
        ).all()
    ]
    if stale_ids:
        for task in await _open_seeded(session, user_id, REVISION_KIND):
            if task.assessment_id in stale_ids and task.title.startswith("Revise "):
                task.status = "done"
                task.completed_at = now
                task.remaining_minutes = 0
                changed += 1
    await session.flush()
    return changed


async def seed_tasks(session: AsyncSession, user_id: str, *, now: datetime | None = None) -> int:
    """Every seeding rule, in order. Called before a plan is built."""
    moment = now or datetime.now(UTC)
    changed = await seed_verify_tasks(session, user_id, now=moment)
    changed += await seed_revision_tasks(session, user_id, now=moment)
    return changed
