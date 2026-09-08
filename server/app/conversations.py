"""Conversation history: list, reopen, archive.

The phone needs these to show past chats and to reopen one with its context
intact. A conversation is only ever created deliberately — a transient network
or model failure must never silently start a new one and lose the thread.
"""

from __future__ import annotations

from datetime import UTC, datetime
from typing import Annotated

from fastapi import APIRouter, Depends, HTTPException, status
from pydantic import BaseModel
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.memory.conversation import get_working_state
from app.models import Conversation, Message

router = APIRouter(prefix="/conversations", tags=["conversations"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


class ConversationOut(BaseModel):
    id: str
    title: str | None
    message_count: int
    updated_at: datetime | None
    has_active_task: bool


class MessageOut(BaseModel):
    id: str
    role: str
    content: str
    status: str
    created_at: datetime | None


class ConversationDetail(BaseModel):
    id: str
    title: str | None
    messages: list[MessageOut]
    # The persisted task state, so the app can show what this chat is doing.
    objective: str | None = None
    next_step: str | None = None


@router.get("", response_model=list[ConversationOut])
async def list_conversations(
    user_id: UserId, session: Db, limit: int = 40
) -> list[ConversationOut]:
    """Recent conversations, newest first."""
    counts = (
        select(Message.conversation_id, func.count().label("n"))
        .group_by(Message.conversation_id)
        .subquery()
    )
    rows = list(
        (
            await session.execute(
                select(Conversation, counts.c.n)
                .outerjoin(counts, counts.c.conversation_id == Conversation.id)
                .where(Conversation.user_id == user_id, Conversation.archived_at.is_(None))
                .order_by(func.coalesce(Conversation.updated_at, Conversation.started_at).desc())
                .limit(max(1, min(limit, 100)))
            )
        ).all()
    )
    out: list[ConversationOut] = []
    for conversation, count in rows:
        state = await get_working_state(session, conversation.id)
        out.append(
            ConversationOut(
                id=conversation.id,
                title=conversation.title,
                message_count=int(count or 0),
                updated_at=conversation.updated_at or conversation.started_at,
                has_active_task=not state.is_empty(),
            )
        )
    return out


@router.get("/{conversation_id}", response_model=ConversationDetail)
async def get_conversation(
    conversation_id: str, user_id: UserId, session: Db, limit: int = 100
) -> ConversationDetail:
    """Reopen a conversation with its persisted history and task state."""
    conversation = await session.get(Conversation, conversation_id)
    if conversation is None or conversation.user_id != user_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Conversation not found.")

    rows = list(
        (
            await session.scalars(
                select(Message)
                .where(Message.conversation_id == conversation_id)
                .order_by(Message.created_at.desc(), Message.id.desc())
                .limit(max(1, min(limit, 300)))
            )
        ).all()
    )
    rows.reverse()
    state = await get_working_state(session, conversation_id)
    return ConversationDetail(
        id=conversation.id,
        title=conversation.title,
        messages=[
            MessageOut(
                id=m.id,
                role=m.role,
                content=m.content,
                status=m.status,
                created_at=m.created_at,
            )
            for m in rows
        ],
        objective=state.objective,
        next_step=state.next_expected_step,
    )


@router.delete("/{conversation_id}", status_code=status.HTTP_204_NO_CONTENT)
async def archive_conversation(conversation_id: str, user_id: UserId, session: Db) -> None:
    """Hide a conversation without destroying it.

    The transcript is often the only record of a decision, so this archives
    rather than deletes.
    """
    conversation = await session.get(Conversation, conversation_id)
    if conversation is None or conversation.user_id != user_id:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "Conversation not found.")
    conversation.archived_at = datetime.now(UTC)
    await session.commit()
