"""Private Android update manifest and APK delivery.

The Dell pulls signed release assets from GitHub into ``UPDATE_DIR``.  These
endpoints only expose those local files; GitHub never receives access to the
Dell or the tailnet.
"""

from __future__ import annotations

import hashlib
import json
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


class UpdateCheck(BaseModel):
    available: bool
    version_code: int
    version_name: str
    sha256: str
    size_bytes: int
    notes: str
    published_at: str
    download_url: str | None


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
    available = manifest.version_code > version_code
    return UpdateCheck(
        **manifest.model_dump(),
        available=available,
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
