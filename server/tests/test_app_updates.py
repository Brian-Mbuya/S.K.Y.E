"""Android release manifest and APK delivery."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path

from fastapi.testclient import TestClient

from app.config import get_settings


def _release(tmp_path: Path, *, version_code: int = 7, notes: str = "Test release") -> bytes:
    apk = b"signed-apk-fixture"
    (tmp_path / "jarvis-latest.apk").write_bytes(apk)
    (tmp_path / "version.json").write_text(
        json.dumps(
            {
                "version_code": version_code,
                "version_name": "0.1.7",
                "sha256": hashlib.sha256(apk).hexdigest(),
                "size_bytes": len(apk),
                "notes": notes,
                "published_at": "2026-09-05T00:00:00Z",
            }
        ),
        encoding="utf-8",
    )
    return apk


def test_check_reports_available(client: TestClient, tmp_path: Path) -> None:
    _release(tmp_path)
    get_settings.cache_clear()
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        response = client.get("/app/update/check", params={"version_code": 1})
        assert response.status_code == 200
        body = response.json()
        assert body["available"] is True
        assert body["version_code"] == 7
        assert body["download_url"] == "/app/update/latest.apk"
    finally:
        settings.android_update_dir = original
        get_settings.cache_clear()


def test_check_reports_current(client: TestClient, tmp_path: Path) -> None:
    _release(tmp_path)
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        body = client.get("/app/update/check", params={"version_code": 7}).json()
        assert body["available"] is False
        assert body["download_url"] is None
    finally:
        settings.android_update_dir = original


def test_download_verifies_and_serves_apk(client: TestClient, tmp_path: Path) -> None:
    expected = _release(tmp_path)
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        response = client.get("/app/update/latest.apk")
        assert response.status_code == 200
        assert response.content == expected
        assert response.headers["content-type"] == "application/vnd.android.package-archive"
    finally:
        settings.android_update_dir = original


def test_missing_release_is_service_unavailable(client: TestClient, tmp_path: Path) -> None:
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        response = client.get("/app/update/check", params={"version_code": 1})
        assert response.status_code == 503
    finally:
        settings.android_update_dir = original


def test_long_release_notes_are_truncated_not_fatal(client: TestClient, tmp_path: Path) -> None:
    """A wordy changelog must never hide a perfectly good release.

    The notes are generated from android/CHANGELOG.md, so nothing here controls
    their length. Rejecting the manifest over them turned a signed, staged APK
    into "No Android release is available yet".
    """
    from app.app_updates import NOTES_LIMIT

    _release(tmp_path, notes="x" * (NOTES_LIMIT * 3))
    get_settings.cache_clear()
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        response = client.get("/app/update/check", params={"version_code": 1})
        assert response.status_code == 200
        body = response.json()
        assert body["available"] is True
        assert len(body["notes"]) == NOTES_LIMIT
        assert body["notes"].endswith("…")
    finally:
        settings.android_update_dir = original
        get_settings.cache_clear()
