"""Manual semester entry (Phase 2).

The endpoints one real semester gets typed into. The behaviours worth testing
are the ones that would cost re-typing: idempotent re-submission, multi-weekday
creation, and cascade on delete.
"""

from collections.abc import AsyncIterator, Iterator

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.auth.jwt import mint_token
from app.config import get_settings
from app.db import Base, get_session
from app.main import app

AUTH = "Authorization"


@pytest.fixture
def client() -> Iterator[TestClient]:
    """A client over a database of its own.

    These tests create and delete the same units repeatedly; sharing the
    session-wide fixture database would make them order-dependent.
    """
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )

    async def _session() -> AsyncIterator[AsyncSession]:
        async with engine.begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
        async with async_sessionmaker(engine, expire_on_commit=False)() as session:
            yield session

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    try:
        yield TestClient(app)
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


@pytest.fixture
def token() -> str:
    return mint_token(get_settings(), subject="brian")


def _headers(token: str) -> dict[str, str]:
    return {AUTH: f"Bearer {token}"}


def _semester(client: TestClient, token: str, label: str = "2026.1") -> dict:
    response = client.post(
        "/academics/semesters",
        headers=_headers(token),
        json={"label": label, "starts_on": "2026-09-01", "ends_on": "2026-12-12"},
    )
    assert response.status_code == 201, response.text
    return response.json()


def _course(client: TestClient, token: str, code: str = "CS401") -> dict:
    response = client.post(
        "/academics/courses",
        headers=_headers(token),
        json={"code": code, "title": "Compiler Design"},
    )
    assert response.status_code == 201, response.text
    return response.json()


# --- profile ---------------------------------------------------------------


def test_profile_reports_that_it_is_missing_rather_than_guessing(
    client: TestClient, token: str
) -> None:
    """First run must be able to tell "no profile" from "profile in UTC" — the
    reminder window is built from this timezone."""
    body = client.get("/academics/profile", headers=_headers(token)).json()
    assert body["exists"] is False
    assert body["tz"] is None


def test_profile_round_trips_a_confirmed_timezone(client: TestClient, token: str) -> None:
    response = client.put(
        "/academics/profile",
        headers=_headers(token),
        json={"tz": "Africa/Nairobi", "display_name": "Brian"},
    )
    assert response.status_code == 200
    assert response.json()["tz"] == "Africa/Nairobi"

    again = client.get("/academics/profile", headers=_headers(token)).json()
    assert again["exists"] is True
    assert again["tz"] == "Africa/Nairobi"
    assert again["display_name"] == "Brian"


def test_a_nonsense_timezone_is_refused(client: TestClient, token: str) -> None:
    response = client.put(
        "/academics/profile", headers=_headers(token), json={"tz": "Mars/Olympus"}
    )
    assert response.status_code == 422


# --- semester --------------------------------------------------------------


def test_resubmitting_a_semester_updates_it_instead_of_failing(
    client: TestClient, token: str
) -> None:
    """Setup gets retried on a phone with bad signal. A duplicate-label 409
    would strand the user with no way forward."""
    first = _semester(client, token)
    second = client.post(
        "/academics/semesters",
        headers=_headers(token),
        json={"label": "2026.1", "starts_on": "2026-09-02"},
    )
    assert second.status_code == 201
    assert second.json()["id"] == first["id"]
    assert second.json()["starts_on"] == "2026-09-02"
    assert len(client.get("/academics/semesters", headers=_headers(token)).json()) == 1


def test_only_one_semester_is_current(client: TestClient, token: str) -> None:
    _semester(client, token, "2026.1")
    _semester(client, token, "2026.2")

    rows = client.get("/academics/semesters", headers=_headers(token)).json()
    assert [row["is_current"] for row in rows].count(True) == 1
    assert rows[0]["label"] == "2026.2"


def test_a_backwards_semester_is_refused(client: TestClient, token: str) -> None:
    response = client.post(
        "/academics/semesters",
        headers=_headers(token),
        json={"label": "Bad", "starts_on": "2026-12-01", "ends_on": "2026-09-01"},
    )
    assert response.status_code == 422


# --- units -----------------------------------------------------------------


def test_a_unit_inherits_the_current_semester(client: TestClient, token: str) -> None:
    """Adding a unit should be code + title. Nothing else should be required."""
    _semester(client, token)
    course = _course(client, token)
    assert course["semester"] == "2026.1"
    assert course["code"] == "CS401"


def test_a_unit_needs_a_semester_to_belong_to(client: TestClient, token: str) -> None:
    response = client.post("/academics/courses", headers=_headers(token), json={"code": "CS401"})
    assert response.status_code == 409
    assert "semester" in response.json()["detail"].lower()


def test_unit_codes_are_normalised_and_unique_per_semester(client: TestClient, token: str) -> None:
    _semester(client, token)
    created = _course(client, token, "  cs401 ")
    assert created["code"] == "CS401"

    duplicate = client.post("/academics/courses", headers=_headers(token), json={"code": "Cs401"})
    assert duplicate.status_code == 409

    # Internal spacing is meaningful: "COSC 464" is a real code shape, so
    # "CS 401" must stay distinct from "CS401" rather than being collapsed.
    spaced = client.post("/academics/courses", headers=_headers(token), json={"code": "CS 401"})
    assert spaced.status_code == 201


def test_a_unit_can_be_edited_and_deleted_with_its_schedule(client: TestClient, token: str) -> None:
    _semester(client, token)
    course = _course(client, token)
    client.post(
        "/academics/timetable",
        headers=_headers(token),
        json={
            "course_id": course["id"],
            "weekdays": [0],
            "start_time": "08:00",
            "end_time": "10:00",
        },
    )
    client.post(
        "/academics/assessments",
        headers=_headers(token),
        json={"course_id": course["id"], "kind": "cat", "assessment_date": "2026-10-01"},
    )

    renamed = client.patch(
        f"/academics/courses/{course['id']}",
        headers=_headers(token),
        json={"lecturer": "Dr. Otieno"},
    )
    assert renamed.json()["lecturer"] == "Dr. Otieno"

    assert (
        client.delete(f"/academics/courses/{course['id']}", headers=_headers(token)).status_code
        == 204
    )
    assert client.get("/academics/timetable", headers=_headers(token)).json() == []
    assert client.get("/academics/assessments", headers=_headers(token)).json() == []


# --- timetable -------------------------------------------------------------


def test_one_submission_creates_every_weekday_of_a_recurring_class(
    client: TestClient, token: str
) -> None:
    """A Mon/Wed/Fri lecture is one action, not three. This is the whole point
    of the entry flow."""
    _semester(client, token)
    course = _course(client, token)

    response = client.post(
        "/academics/timetable",
        headers=_headers(token),
        json={
            "course_id": course["id"],
            "weekdays": [0, 2, 4],
            "start_time": "08:00",
            "end_time": "10:00",
            "venue": "LR 3",
        },
    )
    assert response.status_code == 201
    slots = response.json()
    assert [slot["weekday"] for slot in slots] == [0, 2, 4]
    assert all(slot["venue"] == "LR 3" for slot in slots)
    assert all(slot["course_code"] == "CS401" for slot in slots)


def test_the_slot_timezone_follows_the_profile(client: TestClient, token: str) -> None:
    client.put("/academics/profile", headers=_headers(token), json={"tz": "Africa/Nairobi"})
    _semester(client, token)
    course = _course(client, token)

    slot = client.post(
        "/academics/timetable",
        headers=_headers(token),
        json={
            "course_id": course["id"],
            "weekdays": [1],
            "start_time": "11:00",
            "end_time": "13:00",
        },
    ).json()[0]
    assert slot["tz"] == "Africa/Nairobi"


def test_resubmitting_the_same_slot_does_not_duplicate_it(client: TestClient, token: str) -> None:
    """Duplicated slots become duplicated alarms on the phone."""
    _semester(client, token)
    course = _course(client, token)
    payload = {
        "course_id": course["id"],
        "weekdays": [0, 2],
        "start_time": "08:00",
        "end_time": "10:00",
    }
    first = client.post("/academics/timetable", headers=_headers(token), json=payload).json()
    second = client.post("/academics/timetable", headers=_headers(token), json=payload).json()

    assert {slot["id"] for slot in first} == {slot["id"] for slot in second}
    assert len(client.get("/academics/timetable", headers=_headers(token)).json()) == 2


def test_a_slot_can_be_edited_and_deleted(client: TestClient, token: str) -> None:
    _semester(client, token)
    course = _course(client, token)
    slot = client.post(
        "/academics/timetable",
        headers=_headers(token),
        json={
            "course_id": course["id"],
            "weekdays": [3],
            "start_time": "14:00",
            "end_time": "16:00",
        },
    ).json()[0]

    moved = client.patch(
        f"/academics/timetable/{slot['id']}",
        headers=_headers(token),
        json={"start_time": "15:00", "venue": "Lab 2"},
    )
    assert moved.status_code == 200
    assert moved.json()["start_time"] == "15:00:00"
    assert moved.json()["venue"] == "Lab 2"

    assert (
        client.delete(f"/academics/timetable/{slot['id']}", headers=_headers(token)).status_code
        == 204
    )
    assert client.get("/academics/timetable", headers=_headers(token)).json() == []


def test_an_edit_cannot_invert_a_slot(client: TestClient, token: str) -> None:
    _semester(client, token)
    course = _course(client, token)
    slot = client.post(
        "/academics/timetable",
        headers=_headers(token),
        json={
            "course_id": course["id"],
            "weekdays": [3],
            "start_time": "14:00",
            "end_time": "16:00",
        },
    ).json()[0]

    response = client.patch(
        f"/academics/timetable/{slot['id']}", headers=_headers(token), json={"start_time": "17:00"}
    )
    assert response.status_code == 422


# --- assessments -----------------------------------------------------------


def test_a_deadline_can_be_recorded_before_its_weight_is_known(
    client: TestClient, token: str
) -> None:
    """Weight is often announced later. Not knowing it must not stop the
    deadline being written down."""
    _semester(client, token)
    course = _course(client, token)

    response = client.post(
        "/academics/assessments",
        headers=_headers(token),
        json={
            "course_id": course["id"],
            "kind": "assignment",
            "title": "Lexer lab",
            "assessment_date": "2026-10-03",
            "due_time": "23:59",
            "notes": "Submit on the portal",
        },
    )
    assert response.status_code == 201
    body = response.json()
    assert body["weight"] is None
    assert body["title"] == "Lexer lab"
    assert body["due_time"] == "23:59:00"
    assert body["notes"] == "Submit on the portal"


def test_assessment_kinds_are_constrained(client: TestClient, token: str) -> None:
    _semester(client, token)
    course = _course(client, token)
    response = client.post(
        "/academics/assessments",
        headers=_headers(token),
        json={"course_id": course["id"], "kind": "vibes", "assessment_date": "2026-10-03"},
    )
    assert response.status_code == 422


def test_an_assessment_can_be_edited_and_deleted(client: TestClient, token: str) -> None:
    _semester(client, token)
    course = _course(client, token)
    item = client.post(
        "/academics/assessments",
        headers=_headers(token),
        json={"course_id": course["id"], "kind": "cat", "assessment_date": "2026-10-03"},
    ).json()

    weighted = client.patch(
        f"/academics/assessments/{item['id']}", headers=_headers(token), json={"weight": 30}
    )
    assert weighted.json()["weight"] == 30

    assert (
        client.delete(f"/academics/assessments/{item['id']}", headers=_headers(token)).status_code
        == 204
    )


# --- isolation -------------------------------------------------------------


def test_setup_endpoints_require_a_token(client: TestClient) -> None:
    for method, path in [
        ("get", "/academics/profile"),
        ("get", "/academics/semesters"),
        ("get", "/academics/courses"),
        ("get", "/academics/timetable"),
        ("get", "/academics/assessments"),
    ]:
        assert getattr(client, method)(path).status_code in (401, 403), path


def test_another_users_rows_are_not_found(client: TestClient, token: str) -> None:
    _semester(client, token)
    course = _course(client, token)

    from app.auth.jwt import mint_token
    from app.config import get_settings

    intruder = mint_token(get_settings(), subject="someone-else")
    response = client.patch(
        f"/academics/courses/{course['id']}",
        headers=_headers(intruder),
        json={"title": "Hijacked"},
    )
    assert response.status_code == 404
