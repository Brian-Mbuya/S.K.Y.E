"""Task list REST endpoints for the phone Tasks tab.

Tasks are also manipulable by Jarvis via tools; these give the UI a direct,
owner-scoped view.

2026-10-07 (repair notes Milestone 3): a task keeps the date it was given
(``due_at``), and the phone can skip one (it stays skipped through every sync —
it used to come back as pending on day 8) or delete one for good. Both are
idempotent: a retry over a flaky link is the same act.
"""

from __future__ import annotations

import re
from datetime import UTC, datetime, timedelta

from fastapi import APIRouter, Depends, HTTPException, Response, status
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import Task

router = APIRouter(tags=["tasks"])

# Statuses that are off the list unless asked for.
CLOSED = ("done", "skipped")


class TaskOut(BaseModel):
    id: str
    title: str
    detail: str | None = None
    status: str
    created_at: datetime
    due_at: datetime | None = None


class TaskCreate(BaseModel):
    title: str
    detail: str | None = None
    due_at: datetime | None = None
    # The phone's outbox event id (2026-10-27): a retry of the same create is the same task.
    event_id: str | None = None


def same_words(a: str, b: str) -> bool:
    """Two titles that say the same words, whatever their case, spacing, punctuation or emoji."""

    def words(s: str) -> list[str]:
        return re.findall(r"[^\W_]+", s.lower())

    return words(a) == words(b)


def _out(t: Task) -> TaskOut:
    return TaskOut(
        id=t.id,
        title=t.title,
        detail=t.detail,
        status=t.status,
        created_at=t.created_at,
        due_at=t.due_at,
    )


async def _owned(session: AsyncSession, task_id: str, user_id: str) -> Task:
    task = await session.get(Task, task_id)
    if task is None or task.user_id != user_id:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Task not found.")
    return task


@router.get("/tasks", response_model=list[TaskOut])
async def list_tasks(
    include_done: bool = False,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[TaskOut]:
    stmt = select(Task).where(Task.user_id == user_id)
    if not include_done:
        stmt = stmt.where(Task.status.not_in(CLOSED))
    stmt = stmt.order_by(Task.created_at.desc()).limit(200)
    rows = (await session.execute(stmt)).scalars().all()
    return [_out(t) for t in rows]


@router.post("/tasks", response_model=TaskOut)
async def create_task(
    body: TaskCreate,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    title = body.title.strip()
    if not title:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Title required.")
    # A create the phone retried (its event id seen before) is the task already made.
    if body.event_id:
        seen = (
            await session.execute(
                select(Task).where(Task.user_id == user_id, Task.client_event_id == body.event_id)
            )
        ).scalar_one_or_none()
        if seen is not None:
            return _out(seen)
    # The same task again within a week is the task already there (2026-10-20: one event
    # poster heard nine times became nine tasks). Compared by its words, not its spacing.
    # Only for creates with no event id: a phone create carries one, and two real tasks
    # with the same words ("Buy milk" twice) are two tasks (2026-10-27).
    since = datetime.now(UTC) - timedelta(days=7)
    open_rows = (
        (
            await session.execute(
                select(Task).where(
                    Task.user_id == user_id, Task.status.not_in(CLOSED), Task.created_at >= since
                )
            )
        )
        .scalars()
        .all()
    )
    for existing in open_rows:
        if not body.event_id and same_words(existing.title, title):
            return _out(existing)
    task = Task(
        user_id=user_id,
        title=title,
        detail=(body.detail or "").strip() or None,
        due_at=body.due_at,
        client_event_id=body.event_id,
    )
    session.add(task)
    await session.commit()
    return _out(task)


class TaskEdit(BaseModel):
    """What he changed on the task sheet (2026-10-13); a field left out is left alone."""

    title: str | None = None
    detail: str | None = None
    due_at: datetime | None = None
    # A date taken off: due_at cannot say "none" by being left out.
    clear_due: bool = False


@router.patch("/tasks/{task_id}", response_model=TaskOut)
async def edit_task(
    task_id: str,
    body: TaskEdit,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    """Brian: "why can't i just tap on the task and modify or edit however i want". The same edit
    twice is the same task (idempotent)."""
    task = await _owned(session, task_id, user_id)
    if body.title is not None:
        title = body.title.strip()
        if not title:
            raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Title required.")
        task.title = title
    if body.detail is not None:
        task.detail = body.detail.strip() or None
    if body.clear_due:
        task.due_at = None
    elif body.due_at is not None:
        task.due_at = body.due_at
    await session.commit()
    return _out(task)


@router.post("/tasks/{task_id}/complete", response_model=TaskOut)
async def complete_task(
    task_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    task = await _owned(session, task_id, user_id)
    task.status = "done"
    task.completed_at = datetime.now(UTC)
    await session.commit()
    return _out(task)


@router.post("/tasks/{task_id}/reopen", response_model=TaskOut)
async def reopen_task(
    task_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    """Put a completed (or skipped) task back on the list.

    Undo has to actually undo. The phone marks a task done the moment the
    checkbox is tapped, which is the right latency but the wrong commitment if
    the only way back is retyping it — an "Undo" that restored the row locally
    and left it done on the server would be corrected into a lie by the next
    sync.

    Idempotent: reopening a task that is already open is a no-op, so a retry
    over a flaky link cannot fail on the second attempt.
    """
    task = await _owned(session, task_id, user_id)
    task.status = "pending"
    task.completed_at = None
    await session.commit()
    return _out(task)


@router.post("/tasks/{task_id}/skip", response_model=TaskOut)
async def skip_task(
    task_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TaskOut:
    """He skipped it: off the list for good, not done. Idempotent."""
    task = await _owned(session, task_id, user_id)
    task.status = "skipped"
    await session.commit()
    return _out(task)


@router.delete("/tasks/{task_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_task(
    task_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> Response:
    """Gone, on his word. Deleting a task that is already gone succeeds (idempotent)."""
    task = await session.get(Task, task_id)
    if task is not None and task.user_id == user_id:
        await session.delete(task)
        await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
