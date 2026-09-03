"""FCM HTTP v1 sender. No LLM anywhere in this module.

When no service-account credentials are configured the sender is a no-op that
logs — so reminders still schedule and "fire" (record + advance) without
Firebase; only the push is skipped.
"""

from __future__ import annotations

import asyncio
import json
import logging
from dataclasses import dataclass
from typing import TYPE_CHECKING, Any, Protocol

import httpx
from google.auth.transport.requests import Request
from google.oauth2 import service_account

if TYPE_CHECKING:
    from app.config import Settings

logger = logging.getLogger(__name__)

_SCOPE = "https://www.googleapis.com/auth/firebase.messaging"


@dataclass
class SendResult:
    ok: bool
    unregistered: bool = False  # the token is dead; the device should be deactivated


class FCMSender(Protocol):
    async def send(
        self, token: str, *, title: str, body: str, data: dict[str, str]
    ) -> SendResult: ...


class NoopFCMSender:
    """Used when FCM is not configured. Logs and reports success without sending."""

    async def send(self, token: str, *, title: str, body: str, data: dict[str, str]) -> SendResult:
        logger.info("FCM not configured; would send %r to %s…", title, token[:12])
        return SendResult(ok=True)


class HttpV1FCMSender:
    def __init__(self, credentials_info: dict[str, Any], project_id: str) -> None:
        self._creds = service_account.Credentials.from_service_account_info(  # type: ignore[no-untyped-call]
            credentials_info, scopes=[_SCOPE]
        )
        self._url = f"https://fcm.googleapis.com/v1/projects/{project_id}/messages:send"

    async def _access_token(self) -> str:
        if not self._creds.valid:
            await asyncio.to_thread(self._creds.refresh, Request())
        return str(self._creds.token)

    async def send(self, token: str, *, title: str, body: str, data: dict[str, str]) -> SendResult:
        message = {
            "message": {
                "token": token,
                "notification": {"title": title, "body": body},
                "data": {k: str(v) for k, v in data.items()},
                "android": {"priority": "high"},
            }
        }
        headers = {"Authorization": f"Bearer {await self._access_token()}"}

        backoff = 1.0
        for _ in range(3):
            try:
                async with httpx.AsyncClient(timeout=15.0) as client:
                    resp = await client.post(self._url, headers=headers, json=message)
            except httpx.HTTPError as exc:
                logger.warning("FCM network error: %s", exc)
                await asyncio.sleep(backoff)
                backoff *= 2
                continue
            if resp.status_code == 200:
                return SendResult(ok=True)
            if resp.status_code == 404 or "UNREGISTERED" in resp.text:
                return SendResult(ok=False, unregistered=True)
            if resp.status_code >= 500:
                await asyncio.sleep(backoff)
                backoff *= 2
                continue
            logger.warning("FCM error %s: %s", resp.status_code, resp.text[:200])
            return SendResult(ok=False)
        return SendResult(ok=False)


def _load_credentials(settings: Settings) -> dict[str, Any] | None:
    raw: str | None = None
    if settings.fcm_credentials_json:
        raw = settings.fcm_credentials_json
    elif settings.fcm_credentials_file:
        try:
            with open(settings.fcm_credentials_file, encoding="utf-8") as handle:
                raw = handle.read()
        except OSError as exc:
            logger.warning("could not read FCM credentials file: %s", exc)
            return None
    if raw is None:
        return None
    try:
        data = json.loads(raw)
    except json.JSONDecodeError:
        logger.warning("FCM credentials are not valid JSON")
        return None
    return data if isinstance(data, dict) else None


def get_fcm_sender(settings: Settings) -> FCMSender:
    info = _load_credentials(settings)
    if info is None:
        return NoopFCMSender()
    project_id = settings.fcm_project_id or str(info.get("project_id", ""))
    return HttpV1FCMSender(info, project_id)
