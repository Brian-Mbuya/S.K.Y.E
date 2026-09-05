"""Validated, ephemeral phone context and user-owned attachment retrieval."""

import json
from datetime import datetime
from typing import Any
from zoneinfo import ZoneInfo

from fastapi import HTTPException
from pydantic import BaseModel, Field, field_validator
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import Document, DocumentPage

DEFAULT_TIMEZONE = "Africa/Nairobi"


class PhoneLocation(BaseModel):
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)
    accuracy_m: float = Field(ge=0)
    captured_at: datetime

    @field_validator("captured_at")
    @classmethod
    def aware_timestamp(cls, value: datetime) -> datetime:
        if value.tzinfo is None:
            raise ValueError("Location timestamp must include a timezone")
        return value


class DeviceContext(BaseModel):
    timezone: str = DEFAULT_TIMEZONE
    location: PhoneLocation | None = None

    @field_validator("timezone")
    @classmethod
    def valid_timezone(cls, value: str) -> str:
        try:
            ZoneInfo(value)
        except (ValueError, KeyError) as exc:
            raise ValueError("Unknown IANA timezone") from exc
        return value


def clock_context(device: DeviceContext | None) -> str:
    zone = device.timezone if device else DEFAULT_TIMEZONE
    now = datetime.now(ZoneInfo(zone))
    context: dict[str, Any] = {
        "current_time": now.isoformat(),
        "timezone": zone,
        "weekday": now.strftime("%A"),
        "location": None,
    }
    if device and device.location:
        age = (now - device.location.captured_at).total_seconds()
        if -60 <= age <= 600:
            context["location"] = device.location.model_dump(mode="json")
    return "Current device context (location is a user-shared measurement): " + json.dumps(context)


async def attachment_context(session: AsyncSession, user_id: str, attachment_ids: list[str]) -> str:
    parts: list[str] = []
    remaining = 60000
    for document_id in dict.fromkeys(attachment_ids):
        doc = await session.get(Document, document_id)
        if doc is None or doc.user_id != user_id:
            raise HTTPException(404, "Attachment not found.")
        if doc.ocr_status in {"pending", "processing"}:
            raise HTTPException(409, "Your attachment is still being read. Try again shortly.")
        pages = list(
            (
                await session.scalars(
                    select(DocumentPage)
                    .where(DocumentPage.document_id == doc.id)
                    .order_by(DocumentPage.page_no)
                )
            ).all()
        )
        if doc.ocr_status != "done" or not any(p.text.strip() for p in pages):
            raise HTTPException(
                422, "This attachment could not be read. Re-upload a clearer image."
            )
        parts.append(f"\nAttachment: {doc.filename} (id: {doc.id})")
        for page in pages:
            text = page.text[:remaining]
            remaining -= len(text)
            parts.append(f"\nPage {page.page_no} ({page.ocr_engine}):\n{text}")
            if len(text) < len(page.text):
                parts.append("[Attachment text truncated; do not infer omitted content.]")
            if page.ocr_engine in {"error", "skipped"}:
                parts.append("[This page was not read.]")
    return "\n".join(parts)
