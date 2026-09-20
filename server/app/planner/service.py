"""The planner: gather facts, score, place, record.

This is the only module here that touches the database. ``windows``, ``scoring``
and ``assign`` are pure so they can be tested exhaustively; this one assembles
their inputs from real rows and writes the result down.

Two rules it exists to enforce:

- **The planner owns the clock** (N6). No LLM is called anywhere in this path.
  The "why" strings are the arithmetic, resolved deterministically, so the Today
  screen renders with the model unreachable.
- **Log from day one.** Every run records the free windows it saw, the ceiling
  it worked under, and every candidate's component scores — scheduled or not.
  Learned weights need history and history cannot be backfilled, so this costs
  one table now and is impossible to recover later.

Signals are read only from rows a human has verified, through the same corpus
scope as every other reader: an unverified extraction is a suggestion, and
suggestions must not become tomorrow's schedule.
"""

from __future__ import annotations

from collections import defaultdict
from datetime import UTC, datetime, timedelta
from datetime import date as date_cls
from zoneinfo import ZoneInfo

from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.papers import topic_signals
from app.memory.recall import user_timezone
from app.models import (
    Assessment,
    Course,
    PlannerRun,
    Question,
    ReviewState,
    StudyPlanItem,
    StudySession,
    StudyTask,
    TimetableEvent,
    TopicState,
    UnitTopic,
)
from app.planner.assign import Placement, build_plan, check_hard_constraints
from app.planner.schemas import PlanItemOut, PlanOut
from app.planner.scoring import Candidate, Score, score
from app.planner.seed import seed_tasks
from app.planner.weights import DEFAULT, PlannerConfig
from app.planner.windows import Busy, Interval, free_windows, total_minutes
from app.retrieval.scope import CorpusScope, course_filter

# The candidate kind for due spaced-repetition reviews. A block of this kind has
# no task behind it: its identity is the unit it reviews, and it is ``done``
# when the reviews are, which the FSRS queue records on its own.
REVIEW_KIND = "review"


def _now() -> datetime:
    """The wall clock, read in exactly one place.

    Every scheduling decision here is relative to "now": free windows drop
    anything already past, and urgency is measured against it. So each public
    entry point takes an optional ``now`` and resolves it *once*, then passes
    that instant down — nothing below this level reads the clock again. Two
    reads inside one plan are two different plans.

    This function is the default when no caller supplies one. It exists so
    there is a single seam to pin, rather than a `datetime.now` at every site:
    read directly, they made the suite depend on the hour it ran at. Between
    23:05 and midnight local there is no room left for a 25-minute block, so a
    plan is *correctly* empty — which on CI, running UTC against an
    Africa/Nairobi profile, is a 55-minute window each day in which the build
    goes red with nothing changed.

    Production behaviour is unchanged: this is still the wall clock.
    """
    return datetime.now(UTC)


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


async def classes_on(
    session: AsyncSession, user_id: str, day: date_cls, zone: ZoneInfo
) -> list[Busy]:
    """The user's classes on ``day``, as concrete instants in their timezone."""
    rows = (
        await session.execute(
            select(TimetableEvent, Course.code)
            .join(Course, Course.id == TimetableEvent.course_id)
            .where(
                TimetableEvent.user_id == user_id,
                TimetableEvent.deleted_at.is_(None),
                TimetableEvent.weekday == day.weekday(),
                Course.deleted_at.is_(None),
            )
        )
    ).all()
    busy: list[Busy] = []
    for event, code in rows:
        busy.append(
            Busy(
                start=datetime.combine(day, event.start_time, tzinfo=zone),
                end=datetime.combine(day, event.end_time, tzinfo=zone),
                label=code,
            )
        )
    return busy


async def _paper_shares(
    session: AsyncSession, user_id: str, course_ids: set[str]
) -> dict[str, tuple[float, int]]:
    """topic_id → (share of the course's attemptable marks, papers seen).

    A course with no verified papers contributes nothing, which the scorer reads
    as "unmeasured" rather than "unimportant".
    """
    shares: dict[str, tuple[float, int]] = {}
    for course_id in course_ids:
        signals = await topic_signals(session, user_id, course_id, scope=CorpusScope.PRODUCTION)
        total = sum(s.attemptable_weight for s in signals)
        if total <= 0:
            continue
        for signal in signals:
            shares[signal.topic_id] = (signal.attemptable_weight / total, signal.papers_seen)
    return shares


async def _topic_states(session: AsyncSession, user_id: str) -> dict[str, TopicState]:
    rows = (
        (await session.execute(select(TopicState).where(TopicState.user_id == user_id)))
        .scalars()
        .all()
    )
    return {row.topic_id: row for row in rows}


async def _skipped_slots(session: AsyncSession, user_id: str, zone: ZoneInfo) -> dict[int, int]:
    """Local hour → how many blocks starting then were skipped.

    Evidence that a time of day does not work, used to discount that hour rather
    than to forbid it. Nothing here scolds; it only lowers confidence.
    """
    rows = (
        (
            await session.execute(
                select(StudyPlanItem.start_at)
                .join(StudySession, StudySession.plan_item_id == StudyPlanItem.id)
                .where(
                    StudyPlanItem.user_id == user_id,
                    StudySession.outcome == "skipped",
                )
            )
        )
        .scalars()
        .all()
    )
    counts: dict[int, int] = defaultdict(int)
    for start_at in rows:
        counts[_as_utc(start_at).astimezone(zone).hour] += 1
    return dict(counts)


async def _candidates(
    session: AsyncSession, user_id: str, *, zone: ZoneInfo, now: datetime
) -> list[Candidate]:
    """Open study tasks, enriched with every signal the scorer may see."""
    tasks = (
        (
            await session.execute(
                select(StudyTask).where(
                    StudyTask.user_id == user_id,
                    StudyTask.deleted_at.is_(None),
                    StudyTask.status == "open",
                    StudyTask.remaining_minutes > 0,
                )
            )
        )
        .scalars()
        .all()
    )
    if not tasks:
        return []

    course_ids = {t.course_id for t in tasks if t.course_id}
    courses = {
        c.id: c
        for c in (
            (
                await session.execute(
                    select(Course).where(Course.id.in_(course_ids or {""}), course_filter())
                )
            )
            .scalars()
            .all()
        )
    }
    assessment_ids = {t.assessment_id for t in tasks if t.assessment_id}
    assessments = {
        a.id: a
        for a in (
            (
                await session.execute(
                    select(Assessment).where(
                        Assessment.id.in_(assessment_ids or {""}),
                        Assessment.deleted_at.is_(None),
                    )
                )
            )
            .scalars()
            .all()
        )
    }
    topic_ids = {t.topic_id for t in tasks if t.topic_id}
    topics = {
        t.id: t
        for t in (
            (await session.execute(select(UnitTopic).where(UnitTopic.id.in_(topic_ids or {""}))))
            .scalars()
            .all()
        )
    }

    shares = await _paper_shares(session, user_id, {c for c in course_ids if c})
    states = await _topic_states(session, user_id)

    candidates: list[Candidate] = []
    for task in tasks:
        assessment = assessments.get(task.assessment_id or "")
        due_at = task.due_at
        if due_at is None and assessment is not None:
            due_time = assessment.due_time or datetime.min.time()
            due_at = datetime.combine(assessment.assessment_date, due_time, tzinfo=zone)
        share, papers_seen = shares.get(task.topic_id or "", (None, 0))

        state = states.get(task.topic_id or "")
        days_since = None
        if state is not None and state.last_studied_at is not None:
            days_since = (now - _as_utc(state.last_studied_at)).total_seconds() / 86400.0

        course = courses.get(task.course_id or "")
        topic = topics.get(task.topic_id or "")
        candidates.append(
            Candidate(
                task_id=task.id,
                title=task.title,
                kind=task.kind,
                remaining_minutes=task.remaining_minutes,
                course_id=task.course_id,
                course_code=course.code if course else None,
                topic_id=task.topic_id,
                topic_name=topic.name if topic else None,
                due_at=_as_utc(due_at) if due_at else None,
                assessment_weight=assessment.weight if assessment else None,
                assessment_title=assessment.title if assessment else None,
                paper_share=share,
                papers_seen=papers_seen,
                mastery=state.mastery if state and state.samples else None,
                mastery_samples=state.samples if state else 0,
                days_since_studied=days_since,
                historical_risk=state.historical_risk if state else 0.0,
                skipped_count=state.skipped_count if state else 0,
            )
        )
    return candidates


async def _review_candidates(
    session: AsyncSession, user_id: str, *, now: datetime, config: PlannerConfig
) -> list[Candidate]:
    """Due FSRS reviews, one block per unit.

    M7's second half. The queue already knew what was due; the blocker never
    heard about it, so the Today strip could count twelve overdue reviews and
    plan a day with no room for them. Here they compete with everything else on
    the same six components: the earliest due date is the deadline (a review
    is due *now*, so the block is at least "due now" and "overdue by Nd" after
    that), and the minutes are an estimate per question clamped to one sitting,
    so a hundred overdue questions asks for one block, not the whole day.

    Only verified questions count, through the same rule as every other signal:
    an unverified extraction is a suggestion, and a suggestion does not get
    scheduled.
    """
    rows = (
        await session.execute(
            select(Question.course_id, ReviewState.due_at)
            .join(Question, Question.id == ReviewState.question_id)
            .where(
                ReviewState.user_id == user_id,
                ReviewState.due_at <= now,
                Question.verified_by_user.is_(True),
            )
        )
    ).all()
    if not rows:
        return []

    due: dict[str | None, list[datetime]] = defaultdict(list)
    for course_id, due_at in rows:
        due[course_id].append(_as_utc(due_at))

    courses = {
        c.id: c
        for c in (
            (
                await session.execute(
                    select(Course).where(
                        Course.id.in_({c for c in due if c} or {""}), course_filter()
                    )
                )
            )
            .scalars()
            .all()
        )
    }

    candidates: list[Candidate] = []
    for course_id, dues in sorted(due.items(), key=lambda pair: min(pair[1])):
        course = courses.get(course_id or "")
        count = len(dues)
        minutes = max(
            config.day.min_block_minutes,
            min(config.day.max_block_minutes, count * config.day.review_minutes_each),
        )
        noun = "question" if count == 1 else "questions"
        title = f"Review {count} due {noun}"
        if course is not None:
            title += f" · {course.code}"
        candidates.append(
            Candidate(
                task_id=f"review:{course_id or 'all'}",
                title=title,
                kind=REVIEW_KIND,
                remaining_minutes=minutes,
                course_id=course_id,
                course_code=course.code if course else None,
                due_at=min(dues),
            )
        )
    return candidates


async def _locked_placements(
    session: AsyncSession, user_id: str, day: date_cls
) -> list[StudyPlanItem]:
    return list(
        (
            await session.execute(
                select(StudyPlanItem).where(
                    StudyPlanItem.user_id == user_id,
                    StudyPlanItem.plan_date == day,
                    StudyPlanItem.deleted_at.is_(None),
                    StudyPlanItem.locked.is_(True),
                )
            )
        )
        .scalars()
        .all()
    )


def _to_out(item: StudyPlanItem) -> PlanItemOut:
    return PlanItemOut(
        id=item.id,
        title=item.title,
        kind=item.kind,
        start_at=_as_utc(item.start_at),
        end_at=_as_utc(item.end_at),
        minutes=item.minutes,
        status=item.status,
        locked=item.locked,
        priority_score=item.priority_score,
        reasons=list(item.reasons or []),
        components=dict(item.components or {}),
        task_id=item.task_id,
        course_id=item.course_id,
        topic_id=item.topic_id,
    )


async def generate_plan(
    session: AsyncSession,
    user_id: str,
    *,
    day: date_cls | None = None,
    now: datetime | None = None,
    config: PlannerConfig = DEFAULT,
) -> PlanOut:
    """Build (or rebuild) the plan for one day and persist the run.

    Regeneration replaces unlocked blocks and plans around locked ones. Blocks
    that already have a recorded session are left alone: rewriting history to
    match a new plan would destroy the only evidence the planner learns from.
    """
    tz = await user_timezone(session, user_id)
    zone = ZoneInfo(tz)
    moment = _as_utc(now or _now())
    target = day or moment.astimezone(zone).date()

    busy = await classes_on(session, user_id, target, zone)
    # ``now`` is always supplied, not only for today. It is a no-op for a future
    # day, and for a past one it correctly empties the day rather than offering
    # windows that have already gone — planning a day in the past should return
    # nothing, not raise.
    windows = free_windows(target, zone, busy=busy, shape=config.day, now=moment)

    locked_rows = await _locked_placements(session, user_id, target)
    locked = [
        Placement(
            candidate=Candidate(
                task_id=row.task_id or row.id,
                title=row.title,
                kind=row.kind,
                remaining_minutes=row.minutes,
                course_id=row.course_id,
                topic_id=row.topic_id,
            ),
            score=Score(total=row.priority_score, components=dict(row.components or {})),
            start=_as_utc(row.start_at),
            end=_as_utc(row.end_at),
            minutes=row.minutes,
            locked=True,
        )
        for row in locked_rows
    ]

    candidates = await _candidates(session, user_id, zone=zone, now=moment)
    candidates += await _review_candidates(session, user_id, now=moment, config=config)
    scored = [(candidate, score(candidate, now=moment, config=config)) for candidate in candidates]
    skipped = await _skipped_slots(session, user_id, zone)

    placements = build_plan(
        scored,
        windows,
        now=moment,
        config=config,
        locked=locked,
        skipped_slots=skipped,
    )

    class_intervals: list[Interval] = [(b.start, b.end) for b in busy]
    check_hard_constraints(
        placements,
        busy=class_intervals,
        now=moment,
        ceiling_minutes=config.day.daily_ceiling_minutes,
    )

    run = PlannerRun(
        user_id=user_id,
        plan_date=target,
        tz=tz,
        weights_version=config.version,
        free_minutes=total_minutes(windows),
        scheduled_minutes=sum(p.minutes for p in placements),
        candidate_count=len(scored),
        scheduled_count=len(placements),
        inputs={
            "windows": [
                {"start": s.astimezone(zone).isoformat(), "end": e.astimezone(zone).isoformat()}
                for s, e in windows
            ],
            "classes": [
                {"label": b.label, "start": b.start.isoformat(), "end": b.end.isoformat()}
                for b in busy
            ],
            "daily_ceiling_minutes": config.day.daily_ceiling_minutes,
            "skipped_slots": skipped,
        },
        decisions=[
            {
                "task_id": candidate.task_id,
                "title": candidate.title,
                "scheduled": any(p.candidate.task_id == candidate.task_id for p in placements),
                **candidate_score.as_dict(),
            }
            for candidate, candidate_score in sorted(
                scored, key=lambda pair: pair[1].total, reverse=True
            )
        ],
    )
    session.add(run)
    await session.flush()

    # Replace unlocked, untouched blocks. A block with a session recorded
    # against it is evidence, not a draft.
    existing = (
        (
            await session.execute(
                select(StudyPlanItem).where(
                    StudyPlanItem.user_id == user_id,
                    StudyPlanItem.plan_date == target,
                    StudyPlanItem.deleted_at.is_(None),
                    StudyPlanItem.locked.is_(False),
                    StudyPlanItem.status == "planned",
                )
            )
        )
        .scalars()
        .all()
    )
    for row in existing:
        row.deleted_at = moment

    stored: list[StudyPlanItem] = list(locked_rows)
    for placement in placements:
        if placement.locked:
            continue
        item = StudyPlanItem(
            user_id=user_id,
            planner_run_id=run.id,
            plan_date=target,
            # A review block has no task row; ``review:<unit>`` is the
            # candidate's identity for this run, not a foreign key.
            task_id=(
                None if placement.candidate.kind == REVIEW_KIND else placement.candidate.task_id
            ),
            topic_id=placement.candidate.topic_id,
            course_id=placement.candidate.course_id,
            kind=placement.candidate.kind,
            title=placement.candidate.title,
            # Normalised to UTC before storage. SQLite's DATETIME drops the
            # offset rather than converting it, so an aware local instant would
            # read back as the same wall clock in UTC — a 07:00 EAT block
            # returning as 07:00Z, i.e. inside the 10:00 lecture. Postgres would
            # convert correctly; storing UTC is right on both.
            start_at=_as_utc(placement.start),
            end_at=_as_utc(placement.end),
            minutes=placement.minutes,
            priority_score=placement.score.total,
            reasons=placement.score.reasons,
            components=placement.score.components,
        )
        session.add(item)
        stored.append(item)
    await session.flush()

    scheduled_ids = {p.candidate.task_id for p in placements}
    unscheduled = [
        {
            "task_id": candidate.task_id,
            "title": candidate.title,
            "priority": round(candidate_score.total, 4),
            "remaining_minutes": candidate.remaining_minutes,
        }
        for candidate, candidate_score in sorted(
            scored, key=lambda pair: pair[1].total, reverse=True
        )
        if candidate.task_id not in scheduled_ids
    ]

    return PlanOut(
        plan_date=target,
        timezone=tz,
        generated_at=_as_utc(run.generated_at) if run.generated_at else moment,
        weights_version=config.version,
        free_minutes=run.free_minutes,
        scheduled_minutes=run.scheduled_minutes,
        items=sorted((_to_out(i) for i in stored), key=lambda i: i.start_at),
        unscheduled=unscheduled,
    )


async def get_plan(
    session: AsyncSession,
    user_id: str,
    *,
    day: date_cls | None = None,
    config: PlannerConfig = DEFAULT,
) -> PlanOut:
    """The stored plan for a day. Never generates — reading must not write."""
    tz = await user_timezone(session, user_id)
    zone = ZoneInfo(tz)
    target = day or _now().astimezone(zone).date()

    items = (
        (
            await session.execute(
                select(StudyPlanItem)
                .where(
                    StudyPlanItem.user_id == user_id,
                    StudyPlanItem.plan_date == target,
                    StudyPlanItem.deleted_at.is_(None),
                )
                .order_by(StudyPlanItem.start_at.asc())
            )
        )
        .scalars()
        .all()
    )
    run = (
        await session.execute(
            select(PlannerRun)
            .where(PlannerRun.user_id == user_id, PlannerRun.plan_date == target)
            .order_by(PlannerRun.generated_at.desc())
            .limit(1)
        )
    ).scalar_one_or_none()

    return PlanOut(
        plan_date=target,
        timezone=tz,
        generated_at=_as_utc(run.generated_at) if run and run.generated_at else None,
        weights_version=run.weights_version if run else config.version,
        free_minutes=run.free_minutes if run else 0,
        scheduled_minutes=sum(i.minutes for i in items),
        items=[_to_out(i) for i in items],
    )


async def ensure_plan(
    session: AsyncSession,
    user_id: str,
    *,
    day: date_cls | None = None,
    config: PlannerConfig = DEFAULT,
) -> tuple[PlanOut, bool]:
    """The day's plan, built once if it has never been built.

    An assistant that waits to be told to plan is doing the user's job
    backwards: "Build today's plan" is a button whose only possible answer is
    yes. So the first view of a day builds it.

    ``get_plan`` stays pure — reading must not write — and this is the explicit
    seam where a write is intended, so the one place it happens is greppable.

    The test for "never built" is ``generated_at``, not whether there are items.
    A day can legitimately plan to nothing — no open tasks, or the day is
    nearly over — and an empty-items test would rebuild that day on every
    single view, which is both wasteful and how a locked block gets quietly
    reconsidered all evening.

    Returns the plan and whether this call is what built it.
    """
    existing = await get_plan(session, user_id, day=day, config=config)
    if existing.generated_at is not None and existing.items:
        return existing, False
    # What the day holds is not only what was typed in: unconfirmed questions
    # and upcoming deadlines become tasks before anything is scored. A day
    # already planned to nothing is planned again only when that seeding
    # produced new work — a genuinely empty day stays empty and costs three
    # queries per view, and there are no locked blocks to reconsider.
    seeded = await seed_tasks(session, user_id)
    if existing.generated_at is not None and not seeded:
        return existing, False
    return await generate_plan(session, user_id, day=day, config=config), True


async def reviews_due(session: AsyncSession, user_id: str, *, now: datetime | None = None) -> int:
    moment = _as_utc(now or _now())
    return int(
        (
            await session.execute(
                select(func.count(ReviewState.id)).where(
                    ReviewState.user_id == user_id, ReviewState.due_at <= moment
                )
            )
        ).scalar_one()
    )


async def record_session(
    session: AsyncSession,
    user_id: str,
    *,
    plan_item_id: str,
    outcome: str = "completed",
    actual_minutes: int = 0,
    difficulty: int | None = None,
    reflection: str | None = None,
    now: datetime | None = None,
) -> StudySession | None:
    """Close the loop: what happened, and what it changes for tomorrow.

    A skip is recorded like any other outcome. It raises the topic's historical
    risk — which *raises* tomorrow's priority for that work rather than lowering
    it, because repeatedly unfinished work is the work most worth scheduling —
    and it lowers confidence in the time of day it was planned for. It produces
    no reprimand and no notification.
    """
    item = await session.get(StudyPlanItem, plan_item_id)
    if item is None or item.user_id != user_id or item.deleted_at is not None:
        return None

    moment = _as_utc(now or _now())
    minutes = max(0, actual_minutes)
    if outcome == "skipped":
        minutes = 0
    elif outcome == "completed" and minutes == 0:
        minutes = item.minutes

    record = StudySession(
        user_id=user_id,
        plan_item_id=item.id,
        task_id=item.task_id,
        topic_id=item.topic_id,
        started_at=_as_utc(item.start_at),
        ended_at=moment,
        planned_minutes=item.minutes,
        actual_minutes=minutes,
        difficulty=difficulty,
        reflection=reflection,
        outcome=outcome,
    )
    session.add(record)
    item.status = "done" if outcome == "completed" else outcome

    if item.task_id:
        task = await session.get(StudyTask, item.task_id)
        if task is not None and task.user_id == user_id:
            task.remaining_minutes = max(0, task.remaining_minutes - minutes)
            if task.remaining_minutes == 0 and outcome == "completed":
                task.status = "done"
                task.completed_at = moment

    if item.topic_id:
        state = (
            await session.execute(
                select(TopicState).where(
                    TopicState.user_id == user_id, TopicState.topic_id == item.topic_id
                )
            )
        ).scalar_one_or_none()
        if state is None:
            # Explicit zeros: an ORM ``default`` is applied at INSERT, and this
            # row is incremented before it is flushed.
            state = TopicState(
                user_id=user_id,
                topic_id=item.topic_id,
                course_id=item.course_id,
                mastery=0.0,
                samples=0,
                historical_risk=0.0,
                planned_count=0,
                skipped_count=0,
                minutes_studied=0,
            )
            session.add(state)
        state.planned_count += 1
        if outcome == "skipped":
            state.skipped_count += 1
        else:
            state.minutes_studied += minutes
            state.last_studied_at = moment
        state.historical_risk = (
            state.skipped_count / state.planned_count if state.planned_count else 0.0
        )

    await session.flush()
    return record


async def upcoming_plan_days(
    session: AsyncSession,
    user_id: str,
    *,
    days: int = 7,
    now: datetime | None = None,
    config: PlannerConfig = DEFAULT,
) -> list[PlanOut]:
    """Generate the next ``days`` days, oldest first. Used by the 7-day gate.

    One clock is resolved here and passed down, so every day in the run is
    planned against the same instant. Reading it per day would let a run that
    straddles midnight plan the same date twice and skip another.
    """
    tz = await user_timezone(session, user_id)
    zone = ZoneInfo(tz)
    moment = _as_utc(now or _now())
    today = moment.astimezone(zone).date()
    return [
        await generate_plan(
            session, user_id, day=today + timedelta(days=offset), now=moment, config=config
        )
        for offset in range(max(1, days))
    ]
