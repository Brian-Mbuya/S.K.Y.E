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


def test_a_server_offering_an_older_build_says_so_instead_of_up_to_date(
    client: TestClient, tmp_path: Path
) -> None:
    """The failure that hid for weeks: a dead release sync looked like good news.

    When the Dell stops pulling releases, its manifest keeps describing a build
    the phone has already installed or passed. ``available: false`` was the only
    signal, and the app rendered it as "Jarvis is up to date." — so a pipeline
    that had not produced anything since Phase 4 reported itself as healthy.
    Nobody downgrades by accident, so a server offering something older than the
    installed build is a broken pipeline and has to be named as one.
    """
    _release(tmp_path, version_code=7)
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        body = client.get("/app/update/check", params={"version_code": 19}).json()
        assert body["available"] is False
        assert body["status"] == "server_behind"
        # Both halves of the comparison come back, so the app can show its
        # working rather than asserting a conclusion the user cannot check.
        assert body["version_code"] == 7
        assert body["installed_version_code"] == 19
    finally:
        settings.android_update_dir = original


def test_the_three_outcomes_are_distinguishable(client: TestClient, tmp_path: Path) -> None:
    _release(tmp_path, version_code=7)
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        assert client.get("/app/update/check", params={"version_code": 1}).json()["status"] == (
            "update_available"
        )
        assert client.get("/app/update/check", params={"version_code": 7}).json()["status"] == (
            "current"
        )
        assert client.get("/app/update/check", params={"version_code": 9}).json()["status"] == (
            "server_behind"
        )
    finally:
        settings.android_update_dir = original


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


def _release_with_provenance(
    tmp_path: Path, *, version_code: int = 7, channel: str = "main"
) -> None:
    """A manifest carrying the provenance the OTA workflow now stamps in."""
    apk = b"signed-apk-fixture"
    (tmp_path / "jarvis-latest.apk").write_bytes(apk)
    (tmp_path / "version.json").write_text(
        json.dumps(
            {
                "version_code": version_code,
                "version_name": "0.1.7",
                "sha256": hashlib.sha256(apk).hexdigest(),
                "size_bytes": len(apk),
                "notes": "Test release",
                "published_at": "2026-09-05T00:00:00Z",
                "channel": channel,
                "git_sha": "abc1234",
                "run_number": version_code,
            }
        ),
        encoding="utf-8",
    )


def test_the_check_reports_where_the_build_came_from(client: TestClient, tmp_path: Path) -> None:
    """Provenance travels with the release, so the app can refuse a non-release.

    Without it a workflow_dispatch artifact from any branch looks exactly like a
    published build once it reaches the update directory.
    """
    _release_with_provenance(tmp_path, channel="main")
    get_settings.cache_clear()
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        body = client.get("/app/update/check", params={"version_code": 1}).json()
        assert body["channel"] == "main"
        assert body["git_sha"] == "abc1234"
        assert body["run_number"] == 7
    finally:
        settings.android_update_dir = original
        get_settings.cache_clear()


def test_a_manifest_without_provenance_is_still_a_valid_release(
    client: TestClient, tmp_path: Path
) -> None:
    """Every release published before these fields existed must keep working."""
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
        assert body["channel"] == ""
    finally:
        settings.android_update_dir = original
        get_settings.cache_clear()


def test_the_check_answers_the_backend_version_question_too(
    client: TestClient, tmp_path: Path
) -> None:
    """ "Is my app current?" and "is my server current?" are one moment's question.

    They were answerable only on different screens, which is how a phone months
    ahead of its backend still looked healthy from Settings.
    """
    _release_with_provenance(tmp_path)
    get_settings.cache_clear()
    settings = get_settings()
    original = settings.android_update_dir
    settings.android_update_dir = str(tmp_path)
    try:
        body = client.get("/app/update/check", params={"version_code": 1}).json()
        assert body["server_app_version"] == settings.app_version
        assert body["checked_at"]
    finally:
        settings.android_update_dir = original
        get_settings.cache_clear()
