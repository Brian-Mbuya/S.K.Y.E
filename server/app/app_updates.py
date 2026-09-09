"""Private Android update manifest and APK delivery.

The Dell pulls signed release assets from GitHub into ``UPDATE_DIR``.  These
endpoints only expose those local files; GitHub never receives access to the
Dell or the tailnet.
"""

from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from fastapi import APIRouter, Depends, HTTPException, Query, status
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field, ValidationError, field_validator

from app.config import Settings, get_settings

router = APIRouter(prefix="/app/update", tags=["app-update"])


NOTES_LIMIT = 500


class ReleaseManifest(BaseModel):
    version_code: int = Field(gt=0)
    version_name: str = Field(min_length=1, max_length=64)
    sha256: str = Field(pattern=r"^[a-fA-F0-9]{64}$")
    size_bytes: int = Field(gt=0)
    notes: str = ""
    published_at: str = ""
    # Where this build came from. Absent on anything published before the
    # provenance fields existed, which is why they default rather than fail:
    # an older manifest is still a perfectly good release.
    #
    # `channel` is the reason this is not cosmetic. The OTA workflow only runs
    # on main, but nothing in the artifact said so, so a build fetched from any
    # other run would have been indistinguishable from a published release once
    # it reached /updates. Now the app can refuse to call it one.
    channel: str = ""
    git_sha: str = ""
    run_number: int = 0

    @field_validator("notes")
    @classmethod
    def bound_notes(cls, value: str) -> str:
        """Truncate long release notes; never reject the release over them.

        These notes are generated from a changelog, so their length is not
        controlled here. A hard limit turned a perfectly good signed APK into
        a 503 that read "No Android release is available yet" — the update was
        invisible because its description was wordy. Cosmetic data must not be
        able to hide a release.
        """
        if len(value) <= NOTES_LIMIT:
            return value
        return value[: NOTES_LIMIT - 1].rstrip() + "…"


# What the check found, as a fact about the *relationship* between the phone
# and the release the server is offering — not just a yes/no.
#
# "current" and "server_behind" both used to answer `available: false`, and the
# app rendered both as "Jarvis is up to date." Those are opposite situations: one
# means everything is working, the other means the release sync on the Dell has
# stopped and the server is advertising a build older than the one already
# installed. Collapsing them made a dead pipeline indistinguishable from a
# healthy one, which is how this went unnoticed for weeks.
CURRENT = "current"
UPDATE_AVAILABLE = "update_available"
SERVER_BEHIND = "server_behind"


class UpdateCheck(BaseModel):
    available: bool
    status: str
    version_code: int
    version_name: str
    sha256: str
    size_bytes: int
    notes: str
    published_at: str
    # Passed through from the manifest so the app can refuse an artifact that
    # was never a release. Empty on anything published before the OTA workflow
    # started stamping them.
    channel: str
    git_sha: str
    run_number: int
    download_url: str | None
    # Echoed back so the app can say what it compared against rather than
    # asserting a conclusion the user cannot check.
    installed_version_code: int
    # What the server itself is running, returned with the update answer rather
    # than from a second call. The two questions ("is my app current?" and "is
    # the backend current?") are asked at the same moment and were previously
    # answerable only in different screens.
    server_app_version: str
    # Server clock, so the app can show when this answer was actually produced
    # instead of when it happened to render it.
    checked_at: str


def _paths(settings: Settings) -> tuple[Path, Path]:
    update_dir = Path(settings.android_update_dir).resolve()
    return update_dir / "version.json", update_dir / "jarvis-latest.apk"


def _load_manifest(settings: Settings) -> ReleaseManifest:
    manifest_path, apk_path = _paths(settings)
    try:
        raw: Any = json.loads(manifest_path.read_text(encoding="utf-8"))
        manifest = ReleaseManifest.model_validate(raw)
    except (OSError, json.JSONDecodeError, ValidationError) as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="No Android release is available yet.",
        ) from exc

    if not apk_path.is_file() or apk_path.stat().st_size != manifest.size_bytes:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="The Android release is still synchronizing.",
        )
    return manifest


@router.get("/check", response_model=UpdateCheck)
async def check_update(
    version_code: int = Query(ge=1),
    settings: Settings = Depends(get_settings),
) -> UpdateCheck:
    manifest = _load_manifest(settings)
    if manifest.version_code > version_code:
        status = UPDATE_AVAILABLE
    elif manifest.version_code < version_code:
        # The phone is running something newer than the server offers. Nobody
        # downgrades by accident, so this means the Dell stopped picking up
        # releases — a broken pipeline reported as one, not as good news.
        status = SERVER_BEHIND
    else:
        status = CURRENT
    available = status == UPDATE_AVAILABLE
    return UpdateCheck(
        **manifest.model_dump(),
        available=available,
        status=status,
        installed_version_code=version_code,
        server_app_version=settings.app_version,
        checked_at=datetime.now(UTC).isoformat(),
        download_url="/app/update/latest.apk" if available else None,
    )


@router.get("/latest.apk", response_class=FileResponse)
async def download_latest(settings: Settings = Depends(get_settings)) -> FileResponse:
    manifest = _load_manifest(settings)
    _, apk_path = _paths(settings)

    digest = hashlib.sha256(apk_path.read_bytes()).hexdigest()
    if digest.lower() != manifest.sha256.lower():
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="The Android release failed integrity verification.",
        )

    return FileResponse(
        apk_path,
        media_type="application/vnd.android.package-archive",
        filename=f"jarvis-{manifest.version_name}.apk",
        headers={"Cache-Control": "no-store"},
    )
