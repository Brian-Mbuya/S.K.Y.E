"""Conversation history recall.

The regression this suite exists for: Jarvis was asked what was discussed
yesterday and answered that it had no authoritative record, while every message
sat in the database with a timestamp on it. The record existed; nothing could
read it. So these tests assert the boundary, not the vibe — everything from the
requested day, nothing from the day either side of it, in the user's timezone.
"""

from datetime import UTC, datetime, timedelta
from zoneinfo import ZoneInfo

import pytest
from sqlalchemy.ext.asyncio import AsyncSession

from app.memory.recall import resolve_range
from app.models import Conversation, Message, Profile
from app.permissions.policy import TrustContext
from app.tools.executor import execute_tool
from app.tools.registry import ToolContext

NAIROBI = ZoneInfo("Africa/Nairobi")


def _ctx(session: AsyncSession) -> ToolContext:
    return ToolContext(session=session, user_id="brian")


async def _seed(
    session: AsyncSession,
    *,
    user_id: str = "brian",
    conversation_id: str = "c-hist",
    title: str = "Yesterday's chat",
    turns: list[tuple[datetime, str, str]],
) -> None:
    """Write messages at exact instants. ``turns`` is (when, role, content)."""
    if await session.get(Conversation, conversation_id) is None:
        session.add(Conversation(id=conversation_id, user_id=user_id, title=title))
    for when, role, content in turns:
        session.add(
            Message(
                conversation_id=conversation_id,
                role=role,
                content=content,
                created_at=when.astimezone(UTC),
            )
        )
    await session.commit()


# --- range resolution ----------------------------------------------------------


def test_yesterday_is_a_local_day_not_a_rolling_24_hours() -> None:
    now = datetime(2026, 9, 8, 14, 30, tzinfo=NAIROBI)
    window = resolve_range("yesterday", tz="Africa/Nairobi", now=now)

    assert window.start_utc == datetime(2026, 9, 6, 21, 0, tzinfo=UTC)  # 7 Sep 00:00 EAT
    assert window.end_utc == datetime(2026, 9, 7, 21, 0, tzinfo=UTC)  # 8 Sep 00:00 EAT
    assert window.label == "Monday 7 September 2026"


def test_periods_cover_weeks_and_months() -> None:
    now = datetime(2026, 9, 8, 9, 0, tzinfo=NAIROBI)  # a Tuesday

    this_week = resolve_range("this_week", tz="Africa/Nairobi", now=now)
    assert this_week.start_utc == datetime(2026, 9, 6, 21, 0, tzinfo=UTC)  # Mon 7 Sep local

    last_week = resolve_range("last_week", tz="Africa/Nairobi", now=now)
    assert last_week.start_utc == datetime(2026, 8, 30, 21, 0, tzinfo=UTC)  # Mon 31 Aug local
    assert last_week.end_utc == datetime(2026, 9, 6, 21, 0, tzinfo=UTC)

    last_month = resolve_range("last_month", tz="Africa/Nairobi", now=now)
    assert last_month.start_utc == datetime(2026, 7, 31, 21, 0, tzinfo=UTC)  # 1 Aug local
    assert last_month.end_utc == datetime(2026, 8, 31, 21, 0, tzinfo=UTC)  # 1 Sep local


def test_explicit_dates_beat_the_period_and_accept_a_span() -> None:
    now = datetime(2026, 9, 8, 9, 0, tzinfo=NAIROBI)

    single = resolve_range("today", tz="Africa/Nairobi", date="2026-03-02", now=now)
    assert single.start_utc == datetime(2026, 3, 1, 21, 0, tzinfo=UTC)
    assert single.end_utc == datetime(2026, 3, 2, 21, 0, tzinfo=UTC)

    span = resolve_range("today", tz="Africa/Nairobi", date="2026-03-02..2026-03-04", now=now)
    assert span.end_utc == datetime(2026, 3, 4, 21, 0, tzinfo=UTC)


def test_a_period_it_does_not_know_is_an_error_not_a_guess() -> None:
    with pytest.raises(ValueError, match="unknown period"):
        resolve_range("last fortnight-ish", tz="Africa/Nairobi")
    with pytest.raises(ValueError, match="YYYY-MM-DD"):
        resolve_range("today", tz="Africa/Nairobi", date="the 2nd")


# --- the screenshot, as a test -------------------------------------------------


async def test_yesterday_returns_yesterdays_messages_and_only_those(
    db_session: AsyncSession,
) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    yesterday = (now - timedelta(days=1)).date()
    two_days_ago = (now - timedelta(days=2)).date()

    def at(day: object, hour: int, minute: int = 0) -> datetime:
        return datetime.combine(day, datetime.min.time(), tzinfo=NAIROBI).replace(  # type: ignore[arg-type]
            hour=hour, minute=minute
        )

    await _seed(
        db_session,
        turns=[
            (at(two_days_ago, 12), "user", "the day before, about FSRS"),
            (at(yesterday, 9, 15), "user", "how do I weight the past-paper signal?"),
            (at(yesterday, 9, 16), "assistant", "By attemptable marks, not printed."),
            (at(yesterday, 23, 30), "user", "last thought before bed"),
            (at(now.date(), 8), "user", "today, unrelated"),
        ],
    )

    result = await execute_tool(
        "recall_conversations",
        {"period": "yesterday"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert result.status == "ok"
    payload = result.content
    assert isinstance(payload, dict)

    contents = [m["content"] for c in payload["conversations"] for m in c["messages"]]
    assert contents == [
        "how do I weight the past-paper signal?",
        "By attemptable marks, not printed.",
        "last thought before bed",
    ]
    assert payload["message_count"] == 3
    # The 23:30 local message is 20:30 UTC the same day; a naive UTC-day query
    # would keep it, but one at 01:00 local would wrongly land here too.
    assert all("the day before" not in c and "today, unrelated" not in c for c in contents)


async def test_a_late_night_message_belongs_to_the_local_day_it_was_sent(
    db_session: AsyncSession,
) -> None:
    """01:00 EAT is 22:00 UTC the previous day. It is not yesterday's message."""
    now = datetime.now(UTC).astimezone(NAIROBI)
    today_at_1am = datetime.combine(now.date(), datetime.min.time(), tzinfo=NAIROBI).replace(hour=1)

    await _seed(db_session, turns=[(today_at_1am, "user", "up at 1am")])

    yesterday = await execute_tool(
        "recall_conversations",
        {"period": "yesterday"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    today = await execute_tool(
        "recall_conversations",
        {"period": "today"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(yesterday.content, dict) and isinstance(today.content, dict)
    assert yesterday.content["message_count"] == 0
    assert today.content["message_count"] == 1


async def test_an_empty_window_says_so_rather_than_returning_something_near_it(
    db_session: AsyncSession,
) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    await _seed(
        db_session,
        turns=[(now - timedelta(days=5), "user", "five days ago")],
    )

    result = await execute_tool(
        "recall_conversations",
        {"period": "yesterday"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    assert result.content["message_count"] == 0
    assert result.content["conversations"] == []
    assert result.content["range"]["label"]


async def test_messages_carry_ids_and_timestamps_so_an_answer_can_be_traced(
    db_session: AsyncSession,
) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    await _seed(db_session, turns=[(now.replace(hour=10, minute=0), "user", "traceable")])

    result = await execute_tool(
        "recall_conversations",
        {"period": "today"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    conversation = result.content["conversations"][0]
    assert conversation["conversation_id"] == "c-hist"
    assert conversation["title"] == "Yesterday's chat"
    message = conversation["messages"][0]
    assert message["id"]
    assert message["at"].endswith("+03:00")


async def test_query_filters_within_the_window(db_session: AsyncSession) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    await _seed(
        db_session,
        turns=[
            (now.replace(hour=9), "user", "something about FSRS scheduling"),
            (now.replace(hour=10), "user", "something about the grade calculator"),
        ],
    )

    result = await execute_tool(
        "recall_conversations",
        {"period": "today", "query": "fsrs"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    assert result.content["message_count"] == 1
    assert "FSRS" in result.content["conversations"][0]["messages"][0]["content"]


async def test_history_is_scoped_to_the_user(db_session: AsyncSession) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    await _seed(
        db_session,
        user_id="someone-else",
        conversation_id="c-other",
        title="Not Brian's",
        turns=[(now.replace(hour=11), "user", "another person's message")],
    )

    result = await execute_tool(
        "recall_conversations",
        {"period": "today"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    assert result.content["message_count"] == 0


async def test_a_failed_turn_is_still_history_and_is_labelled(db_session: AsyncSession) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    session_conv = Conversation(id="c-fail", user_id="brian", title="Broke")
    db_session.add(session_conv)
    db_session.add(
        Message(
            conversation_id="c-fail",
            role="user",
            content="this one never got an answer",
            status="failed",
            created_at=now.replace(hour=12).astimezone(UTC),
        )
    )
    await db_session.commit()

    result = await execute_tool(
        "recall_conversations",
        {"period": "today"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    message = result.content["conversations"][0]["messages"][0]
    assert message["status"] == "failed"


async def test_the_profile_timezone_is_used_when_it_differs(db_session: AsyncSession) -> None:
    db_session.add(Profile(user_id="brian", tz="Pacific/Auckland"))
    await db_session.commit()

    result = await execute_tool(
        "recall_conversations",
        {"period": "today"},
        trust_context=TrustContext(),
        ctx=_ctx(db_session),
    )
    assert isinstance(result.content, dict)
    assert result.content["range"]["timezone"] == "Pacific/Auckland"


# --- the activity calendar -----------------------------------------------------


async def test_list_conversation_days_counts_per_local_day(db_session: AsyncSession) -> None:
    now = datetime.now(UTC).astimezone(NAIROBI)
    yesterday = now - timedelta(days=1)
    await _seed(
        db_session,
        turns=[
            (yesterday.replace(hour=9), "user", "a"),
            (yesterday.replace(hour=9, minute=1), "assistant", "b"),
            (now.replace(hour=9), "user", "c"),
        ],
    )

    result = await execute_tool(
        "list_conversation_days", {"days": 7}, trust_context=TrustContext(), ctx=_ctx(db_session)
    )
    assert isinstance(result.content, dict)
    days = {d["date"]: d for d in result.content["days"]}
    assert days[yesterday.date().isoformat()]["messages"] == 2
    assert days[yesterday.date().isoformat()]["from_user"] == 1
    assert days[now.date().isoformat()]["messages"] == 1
    # Silent days are absent rather than zero-filled, so "we didn't talk" is
    # something Jarvis can state rather than infer.
    assert result.content["days_with_activity"] == 2


async def test_recall_tools_are_read_tier(db_session: AsyncSession) -> None:
    from app.tools.registry import REGISTRY

    assert REGISTRY["recall_conversations"].policy.risk == "READ"
    assert REGISTRY["list_conversation_days"].policy.risk == "READ"
