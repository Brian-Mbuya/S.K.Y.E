"""Skye's night on the P4: what Python keeps of the model's reading of his day (2026-10-13)."""

from __future__ import annotations

from fastapi.testclient import TestClient

from app.learning.reflect import (
    Digest,
    HomeStretch,
    Proposal,
    Reflection,
    Stay,
    facts,
    render,
    vouch,
)

DAY = Digest(
    day="Tuesday 13 Oct 2026",
    stays=[
        Stay(
            place="HILLSIDE",
            start="16:53",
            end="18:21",
            minutes=88,
            apps={"study": 40, "social": 12},
        ),
        Stay(place="KINGS", start="13:10", end="14:40", minutes=90, apps={"game": 55}),
    ],
    home=[HomeStretch(key="classday|EVENING", minutes=190, apps={"game": 120})],
    steps=4902,
    resting_pulse=83,
    usual_resting=88,
    peak_pulse=117,
    sleep_minutes=370,
    chats={"GDG Core Team": 23, "COSC 4.1": 9},
    known={"place:HILLSIDE": "Studying"},
    open=["place:KINGS", "band:classday|EVENING"],
)


def test_the_facts_are_lines_the_summary_can_be_checked_against() -> None:
    f = facts(DAY)
    assert (
        "- Hillside 16:53–18:21 (1 h 28 min); on the phone: study apps 40 min, social apps 12 min"
        in f
    )
    assert (
        "- class-day evening block (17:00–21:00): 3 h 10 min of it at home; "
        "on the phone: games 120 min" in f
    )
    assert (
        "Body: steps 4,902; resting pulse 83 (usual 88); highest pulse 117; slept 6 h 10 min" in f
    )
    assert "Chats: GDG Core Team 23 messages; COSC 4.1 9 messages" in f
    user = render(DAY)[1]["content"]
    assert "UNEXPLAINED (propose only for these):" in user
    assert (
        "- place:KINGS (Kings): one of Studying, Training, Hanging out, Work or a club, Errands"
        in user
    )
    assert (
        "- band:classday|EVENING (class-day evening (17:00–21:00) at home): one of Gaming" in user
    )


def test_sentences_with_numbers_the_day_does_not_hold_are_dropped() -> None:
    r = Reflection(
        summary=(
            "You were at Hillside 16:53–18:21, mostly in study apps. "
            "You walked 9,000 steps. "
            "Your resting pulse was 83, under your usual 88."
        ),
        proposals=[],
    )
    summary, _ = vouch(r, DAY)
    assert summary == (
        "You were at Hillside 16:53–18:21, mostly in study apps. "
        "Your resting pulse was 83, under your usual 88."
    )


def test_a_proposal_is_kept_only_for_an_open_key_with_a_listed_value() -> None:
    r = Reflection(
        summary="",
        proposals=[
            Proposal(key="place:KINGS", value="hanging out", because="games 55 min there"),
            Proposal(key="place:HILLSIDE", value="Studying", because="already known"),
            Proposal(key="band:classday|EVENING", value="Partying", because="?"),
            Proposal(key="place:GYM", value="Training", because="not in the day"),
        ],
    )
    _, proposals = vouch(r, DAY)
    assert proposals == [
        {"key": "place:KINGS", "value": "Hanging out", "because": "games 55 min there"}
    ]


def test_a_reason_with_a_made_up_number_is_left_blank_not_the_proposal() -> None:
    r = Reflection(
        summary="",
        proposals=[Proposal(key="band:classday|EVENING", value="Gaming", because="games 300 min")],
    )
    _, proposals = vouch(r, DAY)
    assert proposals == [{"key": "band:classday|EVENING", "value": "Gaming", "because": ""}]


def test_a_block_said_as_a_stay_is_dropped() -> None:
    # 14 Oct, the P4 on his 13 Oct: "You were at home from 08:00 to 12:00, then 12:00 to 17:00"
    # while he was at Hillside from 16:53. A block is a span of the clock; the stays are where he
    # was.
    r = Reflection(
        summary=(
            "You were at home from 17:00 to 21:00. "
            "You were at Hillside 16:53–18:21. "
            "You spent 3 h 10 min of the class-day evening block at home. "
            "You were home for 3 h 10 min in the class-day evening block (17:00–21:00)."
        ),
        proposals=[],
    )
    summary, _ = vouch(r, DAY)
    assert summary == (
        "You were at Hillside 16:53–18:21. "
        "You spent 3 h 10 min of the class-day evening block at home. "
        "You were home for 3 h 10 min in the class-day evening block (17:00–21:00)."
    )


def test_a_guess_must_rest_on_this_days_facts() -> None:
    # 14 Oct: a Saturday's digest listed every open question; the P4 filed weekend mornings under
    # "band:classday|MORNING". Only a place he stayed at, or a home block this day has, may be
    # guessed.
    day = DAY.model_copy(update={"open": [*DAY.open, "band:classday|MORNING", "place:LIBRARY"]})
    r = Reflection(
        summary="",
        proposals=[
            Proposal(key="band:classday|MORNING", value="Studying", because="at home"),
            Proposal(key="place:LIBRARY", value="Studying", because="usually"),
            Proposal(key="band:classday|EVENING", value="Gaming", because="games 120 min"),
        ],
    )
    _, proposals = vouch(r, day)
    assert proposals == [
        {"key": "band:classday|EVENING", "value": "Gaming", "because": "games 120 min"}
    ]


def test_the_digest_routes_need_his_token(client: TestClient) -> None:
    body = {"digest_id": "digest:2026-10-13", "digest": DAY.model_dump()}
    assert client.post("/learning/digests", json=body).status_code == 401
    assert client.get("/learning/reflections").status_code == 401


def test_the_pulse_at_a_place_is_a_fact_the_guess_can_rest_on() -> None:
    # 14 Oct: football at a field read as "Hanging out"; his pulse there says training.
    day = DAY.model_copy(
        update={
            "stays": [Stay(place="FIELD", start="16:00", end="17:35", minutes=95, peak_pulse=168)],
            "open": ["place:FIELD"],
        }
    )
    assert "- Field 16:00–17:35 (1 h 35 min); pulse up to 168" in facts(day)
    r = Reflection(
        summary="",
        proposals=[Proposal(key="place:FIELD", value="Training", because="pulse up to 168")],
    )
    assert vouch(r, day)[1] == [
        {"key": "place:FIELD", "value": "Training", "because": "pulse up to 168"}
    ]


def test_hours_the_phone_was_not_checking_are_named_as_such() -> None:
    day = DAY.model_copy(update={"quiet": ["02:10–06:40"]})
    assert (
        "No readings (the phone was not checking; say nothing about these hours): 02:10–06:40"
        in facts(day)
    )
    assert "No readings" not in facts(DAY)


def test_his_sleep_against_the_guidance_is_said_by_python_not_the_model() -> None:
    from app.learning.reflect import sleep_line

    # 20 Oct eval: the 4B called 7 h 10 min "below the recommended 7-9 hours".
    assert sleep_line(430) == "You slept 7 h 10 min, within the 7–9 h advised for your age."
    assert sleep_line(370).split(",")[1].strip().startswith("under")
    assert sleep_line(None) is None
