"""Task list REST endpoints for the phone Tasks tab.

Tasks are also manipulable by Jarvis via tools; these give the UI a direct,
owner-scoped view.
"""

from __future__ import annotations

from datetime import UTC, datetime

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import Task

router = APIRouter(tags=["tasks"])


class TaskOut(BaseModel):
    id: str
    title: str
    detail: str | None = None
    status: str
    created_at: datetime


class TaskCreate(BaseModel):
    title: str
    detail: str | None = None


@router.get("/tasks", response_model=list[TaskOut])
async def list_tasks(
    include_done: bool = False,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[TaskOut]:
    stmt = select(Task).where(Task.user_id == user_id)
    if not include_done:
        stmt = stmt.where(Task.status != "done")
    stmt = stmt.order_by(Task.created_at.desc()).limit(200)
    rows = (await session.execute(stmt)).scalars().all()
    return [
        TaskOut(id=t.id, title=t.title, detail=t.detail, status=t.status, created_at=t.created_at)
        for t in rows
    ]


@router.post("/tasks", response_model=TaskOut)
async def create_task(
    body: TaskCreate,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    title = body.title.strip()
    if not title:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Title required.")
    task = Task(user_id=user_id, title=title, detail=(body.detail or "").strip() or None)
    session.add(task)
    await session.commit()
    return TaskOut(
        id=task.id,
        title=task.title,
        detail=task.detail,
        status=task.status,
        created_at=task.created_at,
    )


@router.post("/tasks/{task_id}/complete", response_model=TaskOut)
async def complete_task(
    task_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    task = await session.get(Task, task_id)
    if task is None or task.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Task not found.")
    task.status = "done"
    task.completed_at = datetime.now(UTC)
    await session.commit()
    return TaskOut(
        id=task.id,
        title=task.title,
        detail=task.detail,
        status=task.status,
        created_at=task.created_at,
    )


@router.post("/tasks/{task_id}/reopen", response_model=TaskOut)
async def reopen_task(
    task_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    """Put a completed task back on the list.

    Undo has to actually undo. The phone marks a task done the moment the
    checkbox is tapped, which is the right latency but the wrong commitment if
    the only way back is retyping it — an "Undo" that restored the row locally
    and left it done on the server would be corrected into a lie by the next
    sync.

    Idempotent: reopening a task that is already open is a no-op, so a retry
    over a flaky link cannot fail on the second attempt.
    """
    task = await session.get(Task, task_id)
    if task is None or task.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Task not found.")
    task.status = "pending"
    task.completed_at = None
    await session.commit()
    return TaskOut(
        id=task.id,
        title=task.title,
        detail=task.detail,
        status=task.status,
        created_at=task.created_at,
    )
