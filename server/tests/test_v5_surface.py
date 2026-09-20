"""What the v5 server serves, and what it deliberately does not.

Two sources of truth and nothing else: the routes the phone needs are mounted,
and the study tower — chat, the planner, questions, retrieval, the brief — is
not. The modules stay in the tree; this pins that they stay *dormant*.
"""

from __future__ import annotations

from fastapi.testclient import TestClient

from app.main import app

# The routes the phone's `ServerFeatures.REQUIRED` checks for. Change both.
PHONE_NEEDS = {
    "/reminders",
    "/reminders/{reminder_id}",
    "/tasks",
    "/tasks/{task_id}/complete",
    "/academics/timetable/import-pdf",
    "/context/events:batch",
    "/learning/log",
    "/learning/stats",
    "/learning/recommendations/{recommendation_id}/feedback",
}

UNMOUNTED_PREFIXES = (
    "/chat",
    "/conversations",
    "/documents",
    "/questions",
    "/planner",
    "/study",
    "/qa",
    "/search",
    "/brief",
    "/actions",
    "/jobs",
)


def test_the_phone_gets_every_route_it_checks_for() -> None:
    paths = set(app.openapi()["paths"])
    assert PHONE_NEEDS <= paths, sorted(PHONE_NEEDS - paths)


def test_the_study_tower_is_not_served() -> None:
    paths = app.openapi()["paths"]
    mounted = [p for p in paths if p.startswith(UNMOUNTED_PREFIXES)]
    assert mounted == [], mounted
    # And the handlers really are unreachable, not merely undocumented.
    client = TestClient(app)
    assert client.post("/chat", json={"message": "hi"}).status_code == 404
    assert client.get("/planner/today").status_code == 404
    assert client.get("/brief/today").status_code == 404


def test_self_state_reports_the_served_routes() -> None:
    """The phone compares itself against this list, not against a tool registry."""
    from app.auth.jwt import mint_token
    from app.config import get_settings

    client = TestClient(app)
    token = mint_token(get_settings(), subject="brian")
    response = client.get("/self/state", headers={"Authorization": f"Bearer {token}"})
    assert response.status_code == 200, response.text
    served = set(response.json()["served_routes"])
    assert PHONE_NEEDS <= served


def test_the_routine_is_served_back_in_the_seed_files_shape() -> None:
    """Nothing seeded: an empty object, and the phone uses its built-in routine."""
    from app.auth.jwt import mint_token
    from app.config import get_settings

    client = TestClient(app)
    token = mint_token(get_settings(), subject="brian")
    response = client.get("/academics/routine", headers={"Authorization": f"Bearer {token}"})
    assert response.status_code == 200, response.text
    assert response.json() == {}
