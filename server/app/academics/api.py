"""Authenticated timetable import preview and confirmation endpoints."""

from __future__ import annotations

import json
from datetime import UTC, datetime, timedelta
from typing import Any

import jwt
from fastapi import APIRouter, Depends, HTTPException, status
from jwt.exceptions import InvalidTokenError
from pydantic import ValidationError
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.academics.dashboard import today_overview, unit_cards
from app.academics.papers import papers_analysed, topic_signals
from app.academics.schemas import (
    ExtractedTimetablePayload,
    TimetableConfirmRequest,
    TimetableConfirmResponse,
    TimetablePreview,
    TimetablePreviewRequest,
    TimetablePreviewResponse,
    TimetableRow,
    TodayOverview,
    UnitCard,
)
from app.auth.jwt import get_current_user_id
from app.brain.model_config import brain_unavailable, build_brain
from app.brain.provider import BrainProvider
from app.config import Settings, get_settings
from app.db import get_session
from app.models import Course, TimetableEvent
from app.questions.generate import generate_practice
from app.questions.schemas import GeneratedQuestionOut, PracticePaperResponse
from app.retrieval.scope import CorpusScope, course_filter

router = APIRouter(prefix="/academics", tags=["academics"])


@router.get("/overview", response_model=TodayOverview)
async def get_overview(
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> TodayOverview:
    """Deterministic data for the Today dashboard: next class, today's classes,
    and upcoming deadlines. Unknown values are null/empty."""
    return await today_overview(session, user_id)


@router.get("/units", response_model=list[UnitCard])
async def get_units(
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> list[UnitCard]:
    """All of the user's units with real material/question/attempt counts."""
    return await unit_cards(session, user_id)


@router.get("/units/{course_id}/topic-weighting")
async def topic_weighting(
    course_id: str,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> dict[str, Any]:
    """What the verified papers say each topic is worth.

    Separate from the weak-topics endpoint on purpose. "What comes up most" is
    a fact about the papers and "what am I weak on" is a fact about the user;
    serving them from one route would invite a client to render either label
    over whichever number it happened to have.

    An empty list with ``papers_analysed: 0`` means no evidence has been
    verified yet — which a client must show as missing evidence, never as a
    ranking in which every topic scores zero.
    """
    course = await session.get(Course, course_id)
    if course is None or course.user_id != user_id or course.deleted_at is not None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Unit not found.")

    signals = await topic_signals(session, user_id, course_id, scope=CorpusScope.PRODUCTION)
    papers = await papers_analysed(session, user_id, course_id, scope=CorpusScope.PRODUCTION)
    total = sum(signal.attemptable_weight for signal in signals) or 1.0
    return {
        "course_id": course_id,
        "unit": course.code,
        "papers_analysed": papers,
        "topics": [
            {
                "topic_id": signal.topic_id,
                "topic": signal.topic,
                "share_of_marks": round(signal.attemptable_weight / total, 3),
                "expected_marks_per_paper": round(signal.per_paper, 1),
                "questions": signal.question_count,
                "papers_seen": signal.papers_seen,
                "latest_year": signal.latest_year,
            }
            for signal in sorted(signals, key=lambda s: s.attemptable_weight, reverse=True)
        ],
    }


@router.post("/units/{course_id}/practice", response_model=PracticePaperResponse)
async def generate_practice_paper(
    course_id: str,
    count: int = 5,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> PracticePaperResponse:
    """Generate a NEW practice paper for a unit, grounded in its materials."""
    if (blocked := await brain_unavailable(session, settings)) is not None:
        raise HTTPException(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=blocked)
    brain = await build_brain(session, settings)
    try:
        created, grounded = await generate_practice(
            session, user_id, course_id, brain=brain, count=count
        )
    except LookupError as exc:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail=str(exc)) from exc
    await session.commit()

    distribution: dict[str, int] = {}
    for question in created:
        key = question.difficulty or "medium"
        distribution[key] = distribution.get(key, 0) + 1
    note = (
        "Generated using patterns found in your uploaded past papers and notes."
        if grounded
        else "A general practice paper — upload past papers and notes for this unit so I can "
        "match your exams."
    )
    return PracticePaperResponse(
        course_id=course_id,
        grounded=grounded,
        generated=len(created),
        total_marks=sum(q.marks or 0 for q in created),
        difficulty_distribution=distribution,
        note=note,
        questions=[
            GeneratedQuestionOut(
                id=q.id,
                number=q.number,
                text=q.text,
                marks=q.marks,
                difficulty=q.difficulty,
            )
            for q in created
        ],
    )


_PREVIEW_PURPOSE = "timetable_import"
_PREVIEW_TTL_MINUTES = 30
_ALGORITHM = "HS256"


async def structure_timetable(text: str, brain: BrainProvider) -> TimetablePreview:
    """Use exactly one structured-output call; never write during preview."""
    messages: list[dict[str, Any]] = [
        {
            "role": "system",
            "content": (
                "Convert the pasted university timetable into rows. Monday is weekday 0 and "
                "Sunday is 6. Use 24-hour times. Preserve course codes, titles, semester, "
                "lecturer, venue, and IANA timezone when present; use Africa/Nairobi when the "
                "timezone is omitted. Return only facts supported by the pasted text. Put a "
                "JSON array in rows_json. Every object must contain course_code, course_title, "
                "semester, lecturer, weekday, start_time, end_time, venue, and tz. Use empty "
                "strings for unknown text fields."
            ),
        },
        {"role": "user", "content": text},
    ]
    extracted = await brain.reason(
        messages,
        response_model=ExtractedTimetablePayload,
        role="extraction",
    )
    rows = json.loads(extracted.rows_json)
    return TimetablePreview.model_validate({"rows": rows})


def create_preview_token(rows: list[TimetableRow], user_id: str, settings: Settings) -> str:
    now = datetime.now(UTC)
    payload = {
        "sub": user_id,
        "iss": settings.jarvis_jwt_issuer,
        "aud": settings.jarvis_jwt_audience,
        "purpose": _PREVIEW_PURPOSE,
        "rows": [row.model_dump(mode="json") for row in rows],
        "iat": now,
        "exp": now + timedelta(minutes=_PREVIEW_TTL_MINUTES),
    }
    return jwt.encode(payload, settings.jarvis_jwt_secret, algorithm=_ALGORITHM)


def decode_preview_token(token: str, user_id: str, settings: Settings) -> list[TimetableRow]:
    try:
        payload = jwt.decode(
            token,
            settings.jarvis_jwt_secret,
            algorithms=[_ALGORITHM],
            audience=settings.jarvis_jwt_audience,
            issuer=settings.jarvis_jwt_issuer,
        )
        if payload.get("sub") != user_id or payload.get("purpose") != _PREVIEW_PURPOSE:
            raise InvalidTokenError("Wrong timetable preview owner or purpose")
        return TimetablePreview.model_validate({"rows": payload.get("rows")}).rows
    except (InvalidTokenError, ValidationError) as exc:
        raise ValueError("Invalid or expired timetable preview") from exc


async def confirm_timetable_import(
    session: AsyncSession,
    user_id: str,
    rows: list[TimetableRow],
    event_id: str,
) -> TimetableConfirmResponse:
    client_ids = [f"{event_id}:{index}" for index in range(len(rows))]
    existing = list(
        (
            await session.execute(
                select(TimetableEvent)
                .where(
                    TimetableEvent.user_id == user_id,
                    TimetableEvent.deleted_at.is_(None),
                    TimetableEvent.client_event_id.in_(client_ids),
                )
                .order_by(TimetableEvent.client_event_id)
            )
        )
        .scalars()
        .all()
    )
    if existing:
        if len(existing) != len(rows):
            raise RuntimeError("Partial timetable import detected; use a new event_id")
        return TimetableConfirmResponse(
            imported=0,
            event_ids=[event.id for event in existing],
            duplicate=True,
        )

    courses = list(
        (
            await session.execute(
                select(Course).where(
                    Course.user_id == user_id,
                    Course.deleted_at.is_(None),
                    course_filter(),
                )
            )
        )
        .scalars()
        .all()
    )
    by_key = {(course.code, course.semester): course for course in courses}
    for row in rows:
        key = (row.course_code, row.semester)
        if key not in by_key:
            course = Course(
                user_id=user_id,
                code=row.course_code,
                title=row.course_title or row.course_code,
                semester=row.semester,
                lecturer=row.lecturer or None,
            )
            session.add(course)
            by_key[key] = course
    await session.flush()

    events = [
        TimetableEvent(
            user_id=user_id,
            course_id=by_key[(row.course_code, row.semester)].id,
            weekday=row.weekday,
            start_time=row.start_time,
            end_time=row.end_time,
            venue=row.venue or None,
            tz=row.tz,
            client_event_id=client_ids[index],
        )
        for index, row in enumerate(rows)
    ]
    session.add_all(events)
    await session.flush()
    return TimetableConfirmResponse(
        imported=len(events),
        event_ids=[event.id for event in events],
    )


@router.post("/timetable/import/preview")
async def preview_timetable_import(
    request: TimetablePreviewRequest,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> TimetablePreviewResponse:
    if (blocked := await brain_unavailable(session, settings, role="extraction")) is not None:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail=f"Timetable extraction is not configured. {blocked}",
        )
    brain = await build_brain(session, settings)
    try:
        preview = await structure_timetable(request.text, brain)
    except Exception as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="The timetable could not be structured.",
        ) from exc
    return TimetablePreviewResponse(
        rows=preview.rows,
        preview_token=create_preview_token(preview.rows, user_id, settings),
    )


@router.post("/timetable/import/confirm")
async def confirm_timetable_preview(
    request: TimetableConfirmRequest,
    user_id: str = Depends(get_current_user_id),
    settings: Settings = Depends(get_settings),
    session: AsyncSession = Depends(get_session),
) -> TimetableConfirmResponse:
    try:
        rows = decode_preview_token(request.preview_token, user_id, settings)
        result = await confirm_timetable_import(session, user_id, rows, request.event_id)
        await session.commit()
        return result
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
    except RuntimeError as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
