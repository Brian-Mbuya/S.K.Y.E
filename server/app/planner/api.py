"""Planner endpoints.

``GET /planner/today`` is on the Full Today path and must return in one request
without waiting on a model. Nothing here calls the brain.
"""

from __future__ import annotations

from datetime import date as date_cls
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import StudyPlanItem, StudyTask
from app.planner.schemas import (
    PlanOut,
    SessionFeedback,
    SessionOut,
    StudyTaskCreate,
    StudyTaskOut,
    TodayFocus,
)
from app.planner.seed import seed_tasks
from app.planner.service import (
    ensure_plan,
    generate_plan,
    get_plan,
    record_session,
    reviews_due,
)

router = APIRouter(prefix="/planner", tags=["planner"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


@router.post("/tasks", response_model=StudyTaskOut, status_code=status.HTTP_201_CREATED)
async def create_task(payload: StudyTaskCreate, user_id: UserId, session: Db) -> StudyTaskOut:
    minutes = max(1, payload.estimated_minutes)
    task = StudyTask(
        user_id=user_id,
        title=payload.title,
        kind=payload.kind,
        estimated_minutes=minutes,
        remaining_minutes=minutes,
        course_id=payload.course_id,
        topic_id=payload.topic_id,
        assessment_id=payload.assessment_id,
        due_at=payload.due_at,
    )
    session.add(task)
    await session.commit()
    return StudyTaskOut.model_validate(task, from_attributes=True)


@router.get("/tasks", response_model=list[StudyTaskOut])
async def list_tasks(
    user_id: UserId, session: Db, include_done: bool = False
) -> list[StudyTaskOut]:
    stmt = select(StudyTask).where(StudyTask.user_id == user_id, StudyTask.deleted_at.is_(None))
    if not include_done:
        stmt = stmt.where(StudyTask.status == "open")
    rows = (await session.execute(stmt.order_by(StudyTask.created_at.desc()))).scalars().all()
    return [StudyTaskOut.model_validate(r, from_attributes=True) for r in rows]


@router.post("/plan", response_model=PlanOut)
async def build(user_id: UserId, session: Db, day: date_cls | None = None) -> PlanOut:
    """Generate or regenerate a day's plan. Locked blocks survive."""
    await seed_tasks(session, user_id)
    plan = await generate_plan(session, user_id, day=day)
    await session.commit()
    return plan


@router.get("/plan", response_model=PlanOut)
async def read(user_id: UserId, session: Db, day: date_cls | None = None) -> PlanOut:
    """The stored plan. Reading never regenerates."""
    return await get_plan(session, user_id, day=day)


@router.get("/today", response_model=TodayFocus)
async def today(user_id: UserId, session: Db) -> TodayFocus:
    """Today's focus strip. Deterministic, one request, no model call.

    Builds the plan if today has never had one. `POST /plan` remains the
    explicit rebuild, for when the user wants to reconsider a day that already
    has one — the automatic path only ever fires once per day.
    """
    plan, built = await ensure_plan(session, user_id)
    if built:
        await session.commit()
    return TodayFocus(
        plan_date=plan.plan_date,
        items=plan.items,
        free_minutes=plan.free_minutes,
        scheduled_minutes=plan.scheduled_minutes,
        reviews_due=await reviews_due(session, user_id),
        generated_at=plan.generated_at,
    )


@router.post("/items/{item_id}/lock", response_model=PlanOut)
async def lock(item_id: str, user_id: UserId, session: Db, locked: bool = True) -> PlanOut:
    """Pin a block so regeneration plans around it instead of over it."""
    item = await session.get(StudyPlanItem, item_id)
    if item is None or item.user_id != user_id or item.deleted_at is not None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No such plan item.")
    item.locked = locked
    await session.commit()
    return await get_plan(session, user_id, day=item.plan_date)


@router.post("/items/{item_id}/session", response_model=SessionOut)
async def feedback(
    item_id: str, payload: SessionFeedback, user_id: UserId, session: Db
) -> SessionOut:
    """Record what happened. A skip is data, not a failure."""
    if payload.outcome not in ("completed", "partial", "skipped"):
        raise HTTPException(
            status.HTTP_422_UNPROCESSABLE_ENTITY,
            "outcome must be completed, partial or skipped.",
        )
    record = await record_session(
        session,
        user_id,
        plan_item_id=item_id,
        outcome=payload.outcome,
        actual_minutes=payload.actual_minutes,
        difficulty=payload.difficulty,
        reflection=payload.reflection,
    )
    if record is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "No such plan item.")
    await session.commit()
    return SessionOut(
        id=record.id,
        plan_item_id=record.plan_item_id,
        outcome=record.outcome,
        planned_minutes=record.planned_minutes,
        actual_minutes=record.actual_minutes,
        difficulty=record.difficulty,
    )
