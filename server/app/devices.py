"""Device registration for push delivery."""

from datetime import UTC, datetime

from fastapi import APIRouter, Depends
from pydantic import BaseModel
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.models import Device

router = APIRouter()


class DeviceRegister(BaseModel):
    fcm_token: str
    platform: str = "android"


@router.post("/devices/register")
async def register_device(
    body: DeviceRegister,
    user_id: str = Depends(get_current_user_id),
    session: AsyncSession = Depends(get_session),
) -> dict[str, str]:
    existing = (
        await session.execute(select(Device).where(Device.fcm_token == body.fcm_token))
    ).scalar_one_or_none()
    now = datetime.now(UTC)
    if existing is not None:
        existing.user_id = user_id
        existing.platform = body.platform
        existing.active = True
        existing.last_seen_at = now
        device_id = existing.id
    else:
        device = Device(user_id=user_id, fcm_token=body.fcm_token, platform=body.platform)
        session.add(device)
        await session.flush()
        device_id = device.id
    await session.commit()
    return {"device_id": device_id}
