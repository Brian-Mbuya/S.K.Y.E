"""Next place and departure, in shadow, from synthetic place sequences.

No collector exists yet, so these tests are the producer. What they defend:
the sequence is read honestly (runs collapse, UNKNOWN is a gap), the table is
scored on transitions it had not seen, a routine the baseline already nails
does not make the table "ready", the departure outcome is read from the log
and never assumed, and none of it can reach the user.
"""

from __future__ import annotations

from datetime import UTC, datetime, time, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.learning import mobility
from app.learning.mobility import (
    DEPARTURE_TARGET,
    MIN_EDGE,
    MIN_TRANSITIONS,
    NextPlaceTable,
    Stay,
    departure_context,
    replay,
    slot,
    stays,
)
from app.learning.predictor import calibration
from app.models import ContextEvent, Course, Prediction, TimetableEvent

NAIROBI = ZoneInfo("Africa/Nairobi")
# A Monday, local midnight.
TERM_START = datetime(2026, 7, 6, 0, 0, tzinfo=NAIROBI)


def _event(event_id: str, place: str, at: datetime, *, source: str = "place") -> ContextEvent:
    features = {"place": place} if source == "place" else {"unlock_count": 1}
    return ContextEvent(
        user_id="brian",
        event_id=event_id,
        device_id="phone",
        source=source,
        type="observation",
        occurred_at=at.astimezone(UTC),
        privacy_class="behavioural",
        features=features,
    )


def _at(day: datetime, hour: int, minute: int = 0) -> datetime:
    return day.replace(hour=hour, minute=minute)


def _routine(weeks: int, *, informative_afternoons: bool) -> list[tuple[str, datetime]]:
    """A term. Weekdays: HOME → CAMPUS → (LIBRARY or GYM) → (HOME or HOSTEL).

    With ``informative_afternoons`` the 17:00 destination depends on where he
    is leaving from (LIBRARY→HOME, GYM→HOSTEL), which a slot baseline cannot
    know and a transition table can. Without it, every slot has exactly one
    destination and the baseline is unbeatable — the "too regular" case.
    """
    out: list[tuple[str, datetime]] = []
    for week in range(weeks):
        for weekday in range(7):
            day = TERM_START + timedelta(days=week * 7 + weekday)
            out.append(("HOME", _at(day, 0, 5)))
            if weekday < 5:
                out.append(("CAMPUS", _at(day, 8, 30)))
                gym_day = weekday in (1, 3)
                out.append(("GYM" if gym_day else "LIBRARY", _at(day, 13)))
                if informative_afternoons:
                    out.append(("HOSTEL" if gym_day else "HOME", _at(day, 17)))
                    if gym_day:
                        out.append(("HOME", _at(day, 21)))
                else:
                    out.append(("HOME", _at(day, 17)))
            else:
                out.append(("TOWN", _at(day, 11)))
                out.append(("HOME", _at(day, 16)))
    return out


def _events(sequence: list[tuple[str, datetime]]) -> list[ContextEvent]:
    return [_event(f"e{i}", place, at) for i, (place, at) in enumerate(sequence)]


# --- the sequence -------------------------------------------------------------------


def test_runs_of_the_same_place_are_one_stay_and_unknown_is_a_gap() -> None:
    day = TERM_START
    events = [
        _event("a", "HOME", _at(day, 7)),
        _event("b", "HOME", _at(day, 7, 30)),  # a periodic "still here" ping
        _event("c", "UNKNOWN", _at(day, 8, 10)),  # in transit: not a place
        _event("d", "CAMPUS", _at(day, 8, 30)),
        _event("e", "CAMPUS", _at(day, 9)),
        _event("s", "HOME", _at(day, 9, 5), source="screen"),  # not a place event at all
    ]
    sequence = stays(events)
    assert [s.place for s in sequence] == ["HOME", "CAMPUS"]
    assert sequence[0].entered_at == _at(day, 7).astimezone(UTC)
    assert sequence[0].left_at == _at(day, 8, 30).astimezone(UTC)
    assert sequence[1].left_at is None, "the last stay is open"
    assert sequence[0].minutes(now=_at(day, 12).astimezone(UTC)) == 90.0


def test_stays_are_ordered_by_when_they_happened_not_when_they_arrived() -> None:
    """The phone drains an outbox; a batch can carry events out of order."""
    day = TERM_START
    events = [
        _event("late", "CAMPUS", _at(day, 8, 30)),
        _event("early", "HOME", _at(day, 7)),
    ]
    assert [s.place for s in stays(events)] == ["HOME", "CAMPUS"]


def test_the_slot_is_weekday_or_weekend_by_three_hour_bucket() -> None:
    monday_morning = datetime(2026, 7, 6, 8, 59, tzinfo=NAIROBI)
    saturday_evening = datetime(2026, 7, 11, 17, 0, tzinfo=NAIROBI)
    assert slot(monday_morning) == (True, 2)
    assert slot(saturday_evening) == (False, 5)


# --- the table ------------------------------------------------------------------------


def test_the_table_backs_off_to_the_unconditioned_count_when_the_slot_is_thin() -> None:
    table = NextPlaceTable()
    monday = datetime(2026, 7, 6, 8, 30, tzinfo=NAIROBI)
    # One Monday morning is not a rule; three are.
    table.learn("HOME", "CAMPUS", monday)
    guess = table.predict("HOME", monday)
    assert guess is not None
    assert guess.place == "CAMPUS"
    assert guess.backed_off is True
    assert guess.support == 1

    for week in (1, 2):
        table.learn("HOME", "CAMPUS", monday + timedelta(weeks=week))
    settled = table.predict("HOME", monday)
    assert settled is not None
    assert settled.backed_off is False
    assert settled.support == 3
    assert settled.probability == 1.0


def test_the_table_knows_nothing_about_a_place_it_has_never_left() -> None:
    table = NextPlaceTable()
    assert table.predict("GYM", TERM_START) is None
    assert table.baseline(TERM_START) is None


def test_the_table_prints_as_rows_a_person_can_argue_with() -> None:
    table = NextPlaceTable()
    at = datetime(2026, 7, 6, 13, 0, tzinfo=NAIROBI)
    table.learn("CAMPUS", "LIBRARY", at)
    table.learn("CAMPUS", "LIBRARY", at)
    table.learn("CAMPUS", "GYM", at)
    rows = table.as_rows()
    assert rows[0] == {"weekday": True, "hours": "12-15", "from": "CAMPUS", "to": "LIBRARY", "n": 2}
    assert rows[1]["to"] == "GYM" and rows[1]["n"] == 1


# --- scoring ----------------------------------------------------------------------------


def test_a_table_is_scored_on_transitions_it_had_not_seen() -> None:
    """Prequential: the first transition is unscored, every later one was a guess."""
    sequence = stays(_events(_routine(1, informative_afternoons=True)))
    result = replay(sequence, NAIROBI)
    closed = sum(1 for s in sequence if s.left_at is not None)
    # Only the very first transition is unscored — nothing could have guessed
    # it. After that the baseline always has an opinion, and a place the table
    # has never seen him leave is a miss for the table, not a pass.
    assert result.transitions == closed - 1
    assert result.model_correct < result.transitions


def test_the_table_beats_the_baseline_when_where_he_leaves_from_matters() -> None:
    """LIBRARY→HOME, GYM→HOSTEL at the same hour: a slot cannot tell, a table can."""
    result = replay(stays(_events(_routine(6, informative_afternoons=True))), NAIROBI)
    assert result.transitions >= MIN_TRANSITIONS
    assert result.model_accuracy is not None and result.baseline_accuracy is not None
    assert result.model_accuracy >= result.baseline_accuracy + MIN_EDGE
    assert result.ready is True


def test_a_routine_the_baseline_already_nails_does_not_make_the_table_ready() -> None:
    """The research's "too regular" case: the baseline *is* the model. Use it."""
    result = replay(stays(_events(_routine(6, informative_afternoons=False))), NAIROBI)
    assert result.transitions >= MIN_TRANSITIONS
    assert result.model_accuracy is not None and result.baseline_accuracy is not None
    assert abs(result.model_accuracy - result.baseline_accuracy) < MIN_EDGE
    assert result.ready is False


def test_a_fortnight_is_not_enough_to_be_ready_however_good_it_looks() -> None:
    result = replay(stays(_events(_routine(1, informative_afternoons=True))), NAIROBI)
    assert result.transitions < MIN_TRANSITIONS
    assert result.ready is False


async def test_the_report_replays_the_log_and_prints_the_table(db_session: AsyncSession) -> None:
    db_session.add_all(_events(_routine(6, informative_afternoons=True)))
    await db_session.commit()

    now = (TERM_START + timedelta(weeks=6)).astimezone(UTC)
    report = await mobility.next_place_report(db_session, "brian", now=now)
    assert report["ready"] is True
    assert report["transitions"] >= MIN_TRANSITIONS
    assert any(r["from"] == "GYM" and r["to"] == "HOSTEL" for r in report["table"])


# --- departure: the hazard --------------------------------------------------------------


def test_departure_features_are_tokens_and_numbers_with_no_class_capped() -> None:
    stay = Stay("LIBRARY", TERM_START.astimezone(UTC), None)
    now = (TERM_START + timedelta(minutes=95)).astimezone(UTC)
    context = departure_context(
        stay, now=now, local_now=now.astimezone(NAIROBI), minutes_to_class=None
    )
    assert context == {
        "place": "LIBRARY",
        "minutes_here": 95.0,
        "hour": 1,
        "weekday": True,
        "minutes_to_class": 600.0,
        "class_within_hour": False,
    }
    soon = departure_context(
        stay, now=now, local_now=now.astimezone(NAIROBI), minutes_to_class=40.0
    )
    assert soon["minutes_to_class"] == 40.0
    assert soon["class_within_hour"] is True


async def test_minutes_to_next_class_reads_the_timetable(db_session: AsyncSession) -> None:
    course = Course(user_id="brian", code="COSC 473", title="COSC 473", semester="2026S1")
    db_session.add(course)
    await db_session.flush()
    db_session.add(
        TimetableEvent(
            user_id="brian",
            course_id=course.id,
            weekday=TERM_START.weekday(),
            start_time=time(14, 0),
            end_time=time(15, 0),
            tz="Africa/Nairobi",
        )
    )
    await db_session.flush()

    at_noon = _at(TERM_START, 12).astimezone(UTC)
    minutes = await mobility.minutes_to_next_class(db_session, "brian", now=at_noon, zone=NAIROBI)
    assert minutes == 120.0
    after = await mobility.minutes_to_next_class(
        db_session, "brian", now=_at(TERM_START, 16).astimezone(UTC), zone=NAIROBI
    )
    assert after is None, "a class already started is not a class to leave for"


async def test_a_departure_prediction_is_made_only_while_the_place_is_fresh(
    db_session: AsyncSession,
) -> None:
    day = TERM_START
    db_session.add(_event("h", "HOME", _at(day, 7)))
    await db_session.commit()

    fresh = await mobility.shadow_departure(
        db_session, "brian", now=_at(day, 7, 30).astimezone(UTC)
    )
    assert fresh is not None
    assert fresh.target == DEPARTURE_TARGET
    assert fresh.features["place"] == "HOME"
    assert fresh.features["minutes_here"] == 30.0
    assert fresh.outcome is None, "an outcome is observed, never assumed"

    stale = await mobility.shadow_departure(
        db_session, "brian", now=_at(day, 9, 30).astimezone(UTC)
    )
    assert stale is None, "a geofence that has not reported for an hour is not evidence"


async def test_nothing_is_predicted_when_the_phone_has_said_nothing(
    db_session: AsyncSession,
) -> None:
    assert await mobility.shadow_departure(db_session, "brian", now=TERM_START) is None
    outcome = await mobility.tick(db_session, "brian", now=TERM_START)
    assert outcome == {"resolved": 0, "predicted": False, "prediction_id": None}


async def test_leaving_within_the_horizon_is_a_true_outcome(db_session: AsyncSession) -> None:
    day = TERM_START
    db_session.add(_event("h", "HOME", _at(day, 7)))
    await db_session.commit()
    asked = _at(day, 7, 50).astimezone(UTC)
    row = await mobility.shadow_departure(db_session, "brian", now=asked)
    assert row is not None

    db_session.add(_event("c", "CAMPUS", _at(day, 8, 0)))
    await db_session.commit()

    resolved = await mobility.resolve_departures(
        db_session, "brian", now=asked + timedelta(minutes=16)
    )
    assert resolved == 1
    stored = await db_session.get(Prediction, row.id)
    assert stored is not None and stored.outcome is True


async def test_a_later_event_of_any_kind_with_no_departure_is_a_false_outcome(
    db_session: AsyncSession,
) -> None:
    """The phone was alive past the horizon and reported no exit: he stayed."""
    day = TERM_START
    db_session.add(_event("h", "HOME", _at(day, 7)))
    await db_session.commit()
    asked = _at(day, 7, 30).astimezone(UTC)
    row = await mobility.shadow_departure(db_session, "brian", now=asked)
    assert row is not None

    db_session.add(_event("s", "HOME", _at(day, 7, 50), source="screen"))
    await db_session.commit()

    resolved = await mobility.resolve_departures(
        db_session, "brian", now=asked + timedelta(minutes=30)
    )
    assert resolved == 1
    stored = await db_session.get(Prediction, row.id)
    assert stored is not None and stored.outcome is False


async def test_silence_after_the_horizon_leaves_the_outcome_open(
    db_session: AsyncSession,
) -> None:
    """Uploads are batched. An outcome guessed before the batch is a label made up."""
    day = TERM_START
    db_session.add(_event("h", "HOME", _at(day, 7)))
    await db_session.commit()
    asked = _at(day, 7, 30).astimezone(UTC)
    row = await mobility.shadow_departure(db_session, "brian", now=asked)
    assert row is not None

    resolved = await mobility.resolve_departures(
        db_session, "brian", now=asked + timedelta(hours=3)
    )
    assert resolved == 0
    stored = await db_session.get(Prediction, row.id)
    assert stored is not None and stored.outcome is None


async def test_leaving_the_geofence_for_nowhere_in_particular_still_counts_as_leaving(
    db_session: AsyncSession,
) -> None:
    day = TERM_START
    db_session.add(_event("h", "HOME", _at(day, 7)))
    await db_session.commit()
    asked = _at(day, 7, 30).astimezone(UTC)
    row = await mobility.shadow_departure(db_session, "brian", now=asked)
    assert row is not None

    db_session.add(_event("u", "UNKNOWN", _at(day, 7, 40)))
    await db_session.commit()
    await mobility.resolve_departures(db_session, "brian", now=asked + timedelta(minutes=20))
    stored = await db_session.get(Prediction, row.id)
    assert stored is not None and stored.outcome is True


async def test_the_tick_builds_the_person_period_dataset_that_calibration_reads(
    db_session: AsyncSession,
) -> None:
    """Fifteen minutes at a time: ask, wait, read what happened, ask again."""
    day = TERM_START
    db_session.add(_event("h", "HOME", _at(day, 7)))
    await db_session.commit()

    first = await mobility.tick(db_session, "brian", now=_at(day, 7, 15).astimezone(UTC))
    assert first["predicted"] is True and first["resolved"] == 0

    db_session.add(_event("c", "CAMPUS", _at(day, 7, 25)))
    await db_session.commit()

    second = await mobility.tick(db_session, "brian", now=_at(day, 7, 30).astimezone(UTC))
    assert second["resolved"] == 1
    assert second["predicted"] is True, "now asked from CAMPUS"
    await db_session.commit()

    rows = (await db_session.execute(select(Prediction))).scalars().all()
    assert len(rows) == 2
    verdict = await calibration(db_session, "brian", DEPARTURE_TARGET)
    assert verdict["observations"] == 1
    assert verdict["ready"] is False, "one outcome is not a model"

    report = await mobility.report(db_session, "brian", now=_at(day, 8).astimezone(UTC))
    assert report["departure"]["observations"] == 1
    assert report["next_place"]["ready"] is False


# --- it cannot reach the user ---------------------------------------------------------


def test_the_shadow_has_no_route_to_a_notification_or_a_candidate() -> None:
    import inspect

    source = inspect.getsource(mobility)
    for forbidden in ("fcm", "deliver(", "Candidate(", "Recommendation", "notify"):
        assert forbidden not in source, forbidden


def test_the_mobility_tick_is_its_own_scheduler_job() -> None:
    import inspect

    from app.scheduling import scheduler

    source = inspect.getsource(scheduler)
    assert 'id="mobility_tick"' in source
    assert "mobility tick failed" in source
