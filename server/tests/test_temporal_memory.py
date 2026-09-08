"""Temporal claims: the retrieval-mode wall, and reconciliation by evidence.

Two properties this suite exists to hold.

**Historical retrieval is never a side effect of current-state retrieval.** Before
claims existed that was guaranteed by a wall — everything filtered
``valid_to IS NULL`` — and the system was safe by being forgetful. Removing the
wall reintroduces exactly one dangerous failure: a fact that *was* true returned
as though it *is* true.

**A new statement does not automatically retire an old one.** Which of two
conflicting claims wins is a question about evidence, not arrival order.
"""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import pytest
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.claims import add_alias, ensure_entity, record_claim, retire_claim
from app.memory.temporal import (
    ACTIVE,
    CONTRADICTS,
    DEFINITE,
    DISPUTED,
    NO_EVIDENCE,
    RETIRED,
    RETRACTED,
    SUPERSEDES,
    UNCERTAIN,
    MemoryQuery,
    TemporalMode,
    answer_as_of,
    fuzzy_window,
    query_claims,
    resolve_entity,
)
from app.models import Claim, ClaimRelation, Memory
from app.permissions.policy import TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext

JAN = datetime(2026, 1, 1, 9, 0, tzinfo=UTC)


def _day(n: int) -> datetime:
    return JAN + timedelta(days=n)


async def _fact(session: AsyncSession, text: str) -> Memory:
    memory = Memory(user_id="brian", content=text, importance=5)
    session.add(memory)
    await session.flush()
    return memory


async def _claim(
    session: AsyncSession,
    text: str,
    *,
    predicate: str = "lives_in",
    obj: str,
    relation: str = "stated",
    day: int,
    valid_from: datetime | None = None,
    precision: str = "exact",
    timeless: bool = False,
) -> Claim:
    memory = await _fact(session, text)
    claim, _ = await record_claim(
        session,
        "brian",
        memory=memory,
        predicate=predicate,
        subject_text="brian",
        object_text=obj,
        relation=relation,
        asserted_at=_day(day),
        valid_from=valid_from,
        valid_from_precision=precision,
        timeless=timeless,
        now=_day(day),
    )
    return claim


# --- the wall -------------------------------------------------------------------


def test_current_mode_refuses_time_bounds_rather_than_ignoring_them() -> None:
    """Silently dropping them is how a current question answers a historical one."""
    with pytest.raises(ValueError, match="no time bounds"):
        MemoryQuery(mode=TemporalMode.CURRENT, as_of=JAN).validate()


def test_the_historical_modes_require_the_span_they_are_about() -> None:
    with pytest.raises(ValueError, match="requires an instant"):
        MemoryQuery(mode=TemporalMode.AS_OF).validate()
    with pytest.raises(ValueError, match="requires both"):
        MemoryQuery(mode=TemporalMode.BETWEEN, start=JAN).validate()
    with pytest.raises(ValueError, match="end >= start"):
        MemoryQuery(mode=TemporalMode.BETWEEN, start=_day(5), end=_day(1)).validate()


async def test_a_current_query_never_returns_a_fact_that_stopped_being_true(
    db_session: AsyncSession,
) -> None:
    """The invariant the whole phase turns on."""
    await _claim(db_session, "Brian lives in Embu", obj="Embu", day=1)
    await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=20)
    await db_session.commit()

    now = await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.CURRENT))
    assert [m.content for _, m in now] == ["Brian lives in Nairobi"]
    assert all(c.valid_to is None and c.status == ACTIVE for c, _ in now)


async def test_the_same_store_answers_a_past_question_with_the_past_answer(
    db_session: AsyncSession,
) -> None:
    await _claim(db_session, "Brian lives in Embu", obj="Embu", day=1)
    await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=20)
    await db_session.commit()

    then = await query_claims(
        db_session, "brian", MemoryQuery(mode=TemporalMode.AS_OF, as_of=_day(10))
    )
    assert [m.content for _, m in then] == ["Brian lives in Embu"]

    history = await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.HISTORY))
    assert len(history) == 2


async def test_between_returns_everything_true_at_any_point_in_the_span(
    db_session: AsyncSession,
) -> None:
    await _claim(db_session, "Brian lives in Embu", obj="Embu", day=1)
    await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=20)
    await db_session.commit()

    spanning = await query_claims(
        db_session,
        "brian",
        MemoryQuery(mode=TemporalMode.BETWEEN, start=_day(5), end=_day(25)),
    )
    assert {m.content for _, m in spanning} == {"Brian lives in Embu", "Brian lives in Nairobi"}


# --- reconciliation by evidence, not by recency ---------------------------------


async def test_a_stronger_later_claim_retires_an_earlier_guess(
    db_session: AsyncSession,
) -> None:
    """The CAT case: a lecturer's confirmation beats a hedge."""
    guess = await _claim(
        db_session,
        "Brian thinks the CAT is on Friday",
        predicate="cat_date",
        obj="Friday",
        relation="extracted",
        day=3,
    )
    confirmed = await _claim(
        db_session,
        "The lecturer confirmed the CAT is Monday",
        predicate="cat_date",
        obj="Monday",
        relation="stated",
        day=9,
    )
    await db_session.commit()

    assert guess.status == RETIRED
    assert guess.valid_to == confirmed.valid_from
    assert confirmed.status == ACTIVE

    relation = (await db_session.execute(select(ClaimRelation))).scalars().one()
    assert relation.relation == SUPERSEDES
    assert "strength 3 vs 2" in (relation.reason or "")


async def test_a_weaker_later_claim_does_not_overturn_a_confirmed_fact(
    db_session: AsyncSession,
) -> None:
    """The reverse order. Arriving later is not evidence.

    Not covered by the frozen suite, and exactly the case where "newest wins"
    quietly does the wrong thing.
    """
    confirmed = await _claim(
        db_session,
        "The lecturer confirmed the CAT is Monday",
        predicate="cat_date",
        obj="Monday",
        relation="stated",
        day=3,
    )
    hedge = await _claim(
        db_session,
        "Brian thinks the CAT might be Friday",
        predicate="cat_date",
        obj="Friday",
        relation="extracted",
        day=9,
    )
    await db_session.commit()

    assert confirmed.status == ACTIVE
    assert confirmed.valid_to is None
    assert hedge.status == DISPUTED

    relation = (await db_session.execute(select(ClaimRelation))).scalars().one()
    assert relation.relation == CONTRADICTS

    # And the disputed claim never displaces the confirmed one in a current answer.
    now = await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.CURRENT))
    assert now[0][1].content.startswith("The lecturer confirmed")


async def test_equal_strength_falls_back_to_recency(db_session: AsyncSession) -> None:
    old = await _claim(db_session, "Brian lives in Embu", obj="Embu", day=1)
    await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=20)
    await db_session.commit()
    assert old.status == RETIRED


async def test_restating_the_same_value_corroborates_instead_of_duplicating(
    db_session: AsyncSession,
) -> None:
    first = await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=1)
    await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=20)
    await db_session.commit()

    assert first.status == ACTIVE
    assert first.confidence > 1.0 - 1e-9
    relation = (await db_session.execute(select(ClaimRelation))).scalars().one()
    assert relation.relation == "confirms"
    # One live claim, not two copies of the same fact.
    live = await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.CURRENT))
    assert len(live) == 1


async def test_a_sharper_date_for_the_same_fact_clarifies_it(db_session: AsyncSession) -> None:
    vague = await _claim(
        db_session,
        "Brian stopped morning gym sometime in August",
        predicate="gym",
        obj="stopped",
        day=40,
        valid_from=_day(30),
        precision="month",
    )
    await _claim(
        db_session,
        "Brian stopped morning gym on the 12th",
        predicate="gym",
        obj="stopped",
        day=41,
        valid_from=_day(34),
        precision="day",
    )
    await db_session.commit()

    assert vague.status == ACTIVE
    assert vague.valid_from == _day(34)
    assert vague.valid_from_precision == "day"
    relation = (await db_session.execute(select(ClaimRelation))).scalars().one()
    assert relation.relation == "clarifies"


# --- world time is not record time ----------------------------------------------


async def test_a_fact_learned_today_can_have_become_true_last_month(
    db_session: AsyncSession,
) -> None:
    """ "I stopped going to the gym in August", said on 1 September."""
    claim = await _claim(
        db_session,
        "Brian stopped going to the gym",
        predicate="gym",
        obj="stopped",
        day=60,
        valid_from=_day(30),
        precision="month",
    )
    await db_session.commit()

    assert claim.recorded_at == _day(60)
    assert claim.asserted_at == _day(60)
    assert claim.valid_from == _day(30)
    # It was already true a fortnight before Jarvis heard about it.
    at_the_time = await query_claims(
        db_session, "brian", MemoryQuery(mode=TemporalMode.AS_OF, as_of=_day(45))
    )
    assert [m.content for _, m in at_the_time] == ["Brian stopped going to the gym"]


async def test_an_imprecise_date_is_stored_as_imprecise(db_session: AsyncSession) -> None:
    """Invented precision is indistinguishable from knowledge at query time."""
    claim = await _claim(
        db_session,
        "Brian moved sometime in August",
        obj="Nairobi",
        day=60,
        valid_from=_day(30),
        precision="month",
    )
    await db_session.commit()
    assert claim.valid_from_precision == "month"

    with pytest.raises(ValueError, match="precision must be"):
        memory = await _fact(db_session, "x")
        await record_claim(
            db_session, "brian", memory=memory, valid_from_precision="approximately-ish"
        )


# --- expiry has its own door ----------------------------------------------------


async def test_a_fact_that_expires_with_no_replacement_needs_an_explicit_end(
    db_session: AsyncSession,
) -> None:
    """The gap the benchmark exposed.

    "The semester is over" competes with nothing — no claim about *what units I
    take* arrives to displace the old one — so reconciliation cannot see it.
    Without a separate mechanism the fact stays live for ever and is eventually
    reported as current.
    """
    claim = await _claim(
        db_session, "Brian is taking COSC 434", predicate="units", obj="COSC 434", day=1
    )
    await db_session.commit()
    assert claim.status == ACTIVE

    await retire_claim(db_session, "brian", memory_id=claim.memory_id, at=_day(50))
    await db_session.commit()

    assert claim.status == RETIRED
    assert claim.valid_to == _day(50)
    # And the memory behind it closed from the same decision, so the two layers
    # cannot disagree about what is still true.
    memory = await db_session.get(Memory, claim.memory_id)
    assert memory is not None and memory.valid_to is not None
    # SQLite returns the column naive; the instant is what matters.
    closed = memory.valid_to
    closed = closed if closed.tzinfo else closed.replace(tzinfo=UTC)
    assert closed == _day(50)

    assert await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.CURRENT)) == []
    still_then = await query_claims(
        db_session, "brian", MemoryQuery(mode=TemporalMode.AS_OF, as_of=_day(20))
    )
    assert len(still_then) == 1


async def test_forget_closes_the_claim_layer_too(db_session: AsyncSession) -> None:
    claim = await _claim(db_session, "Brian lives in Embu", obj="Embu", day=1)
    await db_session.commit()

    result = await execute_tool(
        "forget",
        {"query": "Embu"},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    await db_session.commit()

    assert result.content == {"forgotten": 1}
    assert claim.status == RETIRED
    assert claim.valid_to is not None


# --- entities are thin, and joined by name --------------------------------------


async def test_two_names_for_one_course_resolve_to_the_same_entity(
    db_session: AsyncSession,
) -> None:
    course = await ensure_entity(db_session, "brian", "COSC 434", kind="course")
    await add_alias(db_session, "brian", course.id, "DS")
    await db_session.commit()

    assert (await resolve_entity(db_session, "brian", "cosc 434")).id == course.id
    assert (await resolve_entity(db_session, "brian", "DS")).id == course.id
    assert await resolve_entity(db_session, "brian", "COSC 999") is None


async def test_ensure_entity_does_not_duplicate(db_session: AsyncSession) -> None:
    first = await ensure_entity(db_session, "brian", "COSC 434", kind="course")
    again = await ensure_entity(db_session, "brian", "COSC 434", kind="course")
    await db_session.commit()
    assert first.id == again.id


async def test_a_claim_without_structure_is_still_a_claim(db_session: AsyncSession) -> None:
    """No ontology is required. Unstructured claims simply cannot be reconciled."""
    memory = await _fact(db_session, "Brian felt rough after leg day")
    claim, relations = await record_claim(db_session, "brian", memory=memory, relation="extracted")
    await db_session.commit()

    assert claim.predicate is None
    assert relations == []
    assert claim.status == ACTIVE


# --- the tool -------------------------------------------------------------------


async def test_the_historical_tool_refuses_to_answer_without_a_time(
    db_session: AsyncSession,
) -> None:
    result = await execute_tool(
        "what_was_true",
        {"topic": "gym"},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    assert isinstance(result.content, dict)
    assert "say when" in result.content["error"]
    assert "search_memory" in result.content["note"]


async def test_the_historical_tool_labels_what_is_no_longer_true(
    db_session: AsyncSession,
) -> None:
    await _claim(
        db_session, "Brian goes to the gym on Monday mornings", predicate="gym", obj="mon", day=1
    )
    await _claim(db_session, "Brian no longer goes to the gym", predicate="gym", obj="none", day=8)
    await db_session.commit()

    result = await execute_tool(
        "what_was_true",
        {"topic": "gym", "on_date": _day(4).date().isoformat()},
        trust_context=TrustContext(),
        ctx=ToolContext(session=db_session, user_id="brian"),
    )
    assert isinstance(result.content, dict)
    facts = result.content["facts"]
    assert len(facts) == 1
    assert facts[0]["fact"].startswith("Brian goes to the gym")
    # The whole reason this tool is separate: it must never look like current state.
    assert facts[0]["still_true"] is False
    assert facts[0]["true_until"]
    assert facts[0]["evidence"] == "you said so"


async def test_the_historical_tool_is_read_tier() -> None:
    from app.tools.registry import REGISTRY

    assert REGISTRY["what_was_true"].policy.risk == "READ"


# --- 7C.3: what the hardened benchmark found ------------------------------------


async def test_a_retroactive_correction_deletes_the_interval_rather_than_ending_it(
    db_session: AsyncSession,
) -> None:
    """ "I was wrong, it was always Monday" is not a change of state.

    Found by the hardened suite: a retracted claim was still reachable through
    AS_OF, so a mistake survived as history and Jarvis could later recount
    Friday as something that had been the case.
    """
    wrong = await _claim(
        db_session, "The CAT is on Friday", predicate="cat_date", obj="Friday", day=3
    )
    memory = await _fact(db_session, "The CAT is on Monday")
    right, relations = await record_claim(
        db_session,
        "brian",
        memory=memory,
        predicate="cat_date",
        subject_text="the CAT",
        object_text="Monday",
        relation="stated",
        asserted_at=_day(9),
        corrects_memory_id=wrong.memory_id,
        now=_day(9),
    )
    await db_session.commit()

    assert wrong.status == RETRACTED
    assert [r.relation for r in relations] == ["retracts"]
    assert right.status == ACTIVE

    # Not true now, and not true then either — because it never was.
    assert await query_claims(
        db_session, "brian", MemoryQuery(mode=TemporalMode.AS_OF, as_of=_day(5))
    ) == [] or all(
        c.id != wrong.id
        for c, _ in await query_claims(
            db_session, "brian", MemoryQuery(mode=TemporalMode.AS_OF, as_of=_day(5))
        )
    )
    everything = await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.HISTORY))
    assert wrong.id not in {c.id for c, _ in everything}


async def test_a_retirement_stays_history_even_though_a_retraction_does_not(
    db_session: AsyncSession,
) -> None:
    """The distinction, side by side. Embu was true; Friday never was."""
    embu = await _claim(db_session, "Brian lives in Embu", obj="Embu", day=1)
    await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=20)
    await db_session.commit()

    assert embu.status == RETIRED
    then = await query_claims(
        db_session, "brian", MemoryQuery(mode=TemporalMode.AS_OF, as_of=_day(10))
    )
    assert embu.id in {c.id for c, _ in then}


async def test_an_interval_that_was_already_over_when_reported_is_not_current(
    db_session: AsyncSession,
) -> None:
    """ "I lived in Nairobi from May to July", said in September.

    Found by the hardened suite: the claim carried the right dates but the
    memory behind it stayed open, so ordinary recall offered a finished chapter
    of the user's life as though it were today.
    """
    memory = await _fact(db_session, "Brian lived in Nairobi from May to July")
    claim, _ = await record_claim(
        db_session,
        "brian",
        memory=memory,
        predicate="lives_in",
        subject_text="brian",
        object_text="Nairobi",
        relation="stated",
        asserted_at=_day(92),
        valid_from=_day(40),
        valid_to=_day(70),
        now=_day(92),
    )
    await db_session.commit()

    assert claim.status == RETIRED
    assert memory.valid_to is not None, "a closed interval is not a current fact"
    assert await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.CURRENT)) == []

    at_the_time = await query_claims(
        db_session, "brian", MemoryQuery(mode=TemporalMode.AS_OF, as_of=_day(55))
    )
    assert [m.content for _, m in at_the_time] == ["Brian lived in Nairobi from May to July"]


async def test_a_late_historical_fact_does_not_displace_the_current_state(
    db_session: AsyncSession,
) -> None:
    chuka = await _claim(db_session, "Brian lives in Chuka", obj="Chuka", day=85)
    memory = await _fact(db_session, "Brian lived in Nairobi from May to July")
    await record_claim(
        db_session,
        "brian",
        memory=memory,
        predicate="lives_in",
        subject_text="brian",
        object_text="Nairobi",
        relation="stated",
        asserted_at=_day(92),
        valid_from=_day(40),
        valid_to=_day(70),
        now=_day(92),
    )
    await db_session.commit()

    # Filling in the past says nothing about the present.
    assert chuka.status == ACTIVE
    assert chuka.valid_to is None


async def test_two_equally_good_accounts_of_one_fixed_fact_stay_conflicted(
    db_session: AsyncSession,
) -> None:
    """Picking the later one is a guess dressed as an answer."""
    lt3 = await _claim(
        db_session, "The exam is in LT3", predicate="exam_venue", obj="LT3", day=4, timeless=True
    )
    lt7 = await _claim(
        db_session, "The exam is in LT7", predicate="exam_venue", obj="LT7", day=11, timeless=True
    )
    await db_session.commit()

    assert lt3.status == DISPUTED
    assert lt7.status == DISPUTED
    relation = (await db_session.execute(select(ClaimRelation))).scalars().one()
    assert relation.relation == CONTRADICTS
    # Neither is offered as settled.
    assert await query_claims(db_session, "brian", MemoryQuery(mode=TemporalMode.CURRENT)) == []


async def test_a_changing_state_still_supersedes_rather_than_conflicting(
    db_session: AsyncSession,
) -> None:
    """The other half of the rule: not every second statement is a disagreement."""
    embu = await _claim(db_session, "Brian lives in Embu", obj="Embu", day=1)
    nairobi = await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=20)
    await db_session.commit()

    assert embu.status == RETIRED
    assert nairobi.status == ACTIVE


# --- precision-aware verdicts ----------------------------------------------------


def test_a_coarse_bound_spans_the_whole_unit_it_is_known_to() -> None:
    lo, hi = fuzzy_window(datetime(2026, 8, 14, 12, tzinfo=UTC), "month")
    assert lo == datetime(2026, 8, 1, tzinfo=UTC)
    assert hi == datetime(2026, 9, 1, tzinfo=UTC)

    lo, hi = fuzzy_window(datetime(2026, 12, 14, tzinfo=UTC), "month")
    assert hi == datetime(2027, 1, 1, tzinfo=UTC), "December must roll the year"

    lo, hi = fuzzy_window(datetime(2026, 8, 14, tzinfo=UTC), "year")
    assert (lo, hi) == (datetime(2026, 1, 1, tzinfo=UTC), datetime(2027, 1, 1, tzinfo=UTC))


async def test_inside_an_imprecise_bound_the_honest_answer_is_that_it_cannot_be_told(
    db_session: AsyncSession,
) -> None:
    """ "I stopped the gym sometime in August."

    Well before August: definitely yes. Inside August: the record does not
    support a yes or a no, and saying so beats inventing the precision.
    """
    memory = await _fact(db_session, "Brian went to the gym")
    await record_claim(
        db_session,
        "brian",
        memory=memory,
        predicate="gym",
        subject_text="brian",
        object_text="yes",
        relation="stated",
        asserted_at=datetime(2026, 9, 1, tzinfo=UTC),
        valid_from=datetime(2026, 1, 5, tzinfo=UTC),
        valid_to=datetime(2026, 8, 14, tzinfo=UTC),
        valid_to_precision="month",
        now=datetime(2026, 9, 1, tzinfo=UTC),
    )
    await db_session.commit()

    assert await answer_as_of(db_session, "brian", at=datetime(2026, 5, 1, tzinfo=UTC)) == DEFINITE
    assert (
        await answer_as_of(db_session, "brian", at=datetime(2026, 8, 20, tzinfo=UTC)) == UNCERTAIN
    )
    assert (
        await answer_as_of(db_session, "brian", at=datetime(2026, 11, 1, tzinfo=UTC)) == NO_EVIDENCE
    )


async def test_abstaining_from_everything_is_not_a_way_to_pass(
    db_session: AsyncSession,
) -> None:
    """A sharp record must produce a definite answer, or the metric is gameable."""
    await _claim(db_session, "Brian lives in Nairobi", obj="Nairobi", day=1)
    await db_session.commit()
    assert await answer_as_of(db_session, "brian", at=_day(10)) == DEFINITE
