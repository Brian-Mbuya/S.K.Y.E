"""What the phone learned survives a reinstall (2026-10-27): kept by name, given back whole."""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient

from app.auth.jwt import mint_token
from app.config import get_settings


@pytest.fixture
def headers() -> dict[str, str]:
    return {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian-memory')}"}


def test_a_part_kept_is_given_back(client: TestClient, headers: dict[str, str]) -> None:
    spots = [{"label": "LIBRARY @ Brian", "lat": -0.33, "lon": 37.65, "radiusM": 150}]
    assert client.put("/phone-memory/spots", headers=headers, json=spots).status_code == 200
    got = client.get("/phone-memory", headers=headers).json()
    assert got["spots"]["data"] == spots
    # A later copy replaces the earlier one.
    assert client.put("/phone-memory/spots", headers=headers, json=[]).status_code == 200
    got = client.get("/phone-memory", headers=headers).json()
    assert got["spots"]["data"] == []
    assert "saved_at" in got["spots"]


def test_an_unknown_part_is_refused(client: TestClient, headers: dict[str, str]) -> None:
    assert client.put("/phone-memory/messages", headers=headers, json={"x": 1}).status_code == 404


def test_it_needs_his_token(client: TestClient) -> None:
    assert client.get("/phone-memory").status_code in (401, 403)
