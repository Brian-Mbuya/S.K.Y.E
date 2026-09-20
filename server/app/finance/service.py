"""Money, from M-Pesa messages the phone parsed (v5 3d, widened 2026-09-20).

Safaricom has no API a person can use, so the ledger is the messages: the
phone reads every M-Pesa SMS and notification, parses it to numbers and
publishes one ``finance`` event per transaction, idempotent on the
transaction code. This module is the arithmetic over those rows — nothing here
guesses, and nothing here calls a model.

Each event carries, as the phone could read it: ``amount_kes``, ``direction``
(in / out), ``kind`` (send, receive, paybill, buygoods, withdraw, deposit,
airtime, fuliza, fuliza_repay, mshwari, reversal, unknown), ``counterparty``,
``fee_kes``, ``balance_kes`` (when the message said), ``fuliza_outstanding_kes``
and ``fuliza_due`` (when it was a Fuliza message), and ``txn_code``.

Fuliza is an overdraft: a Fuliza message means the balance was short and the
difference was borrowed, so what the owner actually has is the balance *minus*
what is outstanding. Every number here that says "balance" means that.
"""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from statistics import median
from typing import Any

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import ContextEvent

SPEND_BASELINE_WEEKS = 8
SPEND_BASELINE_MIN_WEEKS = 3
# A Fuliza draw is the shortfall on a payment that is reported on its own;
# counting both would count the same shilling twice. Repayments are money
# leaving, but to Safaricom for a debt already spent — not spend either.
NOT_SPEND = frozenset({"fuliza", "fuliza_repay", "reversal", "deposit"})


def _as_utc(dt: datetime) -> datetime:
    return dt.astimezone(UTC) if dt.tzinfo else dt.replace(tzinfo=UTC)


def _number(value: Any) -> float | None:
    return float(value) if isinstance(value, int | float) and not isinstance(value, bool) else None


@dataclass
class Position:
    """What he has right now, as of the last message that said."""

    balance_kes: float | None = None
    balance_at: datetime | None = None
    fuliza_outstanding_kes: float = 0.0
    fuliza_due: str | None = None

    @property
    def effective_kes(self) -> float | None:
        if self.balance_kes is None:
            return None
        return self.balance_kes - self.fuliza_outstanding_kes


@dataclass
class Week:
    out_kes: float = 0.0
    in_kes: float = 0.0
    by_kind: dict[str, float] = field(default_factory=dict)
    transactions: int = 0


@dataclass
class Summary:
    position: Position
    this_week: Week
    usual_week_out_kes: float | None
    weeks_known: int
    last_transaction: dict[str, Any] | None


async def _events(
    session: AsyncSession, user_id: str, *, since: datetime, until: datetime
) -> list[ContextEvent]:
    return list(
        (
            await session.execute(
                select(ContextEvent)
                .where(
                    ContextEvent.user_id == user_id,
                    ContextEvent.source == "finance",
                    ContextEvent.occurred_at >= since,
                    ContextEvent.occurred_at <= until,
                )
                .order_by(ContextEvent.occurred_at.asc())
            )
        )
        .scalars()
        .all()
    )


def is_spend(features: dict[str, Any]) -> bool:
    if features.get("direction") != "out":
        return False
    kind = str(features.get("kind", "unknown"))
    return kind not in NOT_SPEND


async def weekly_totals(
    session: AsyncSession, user_id: str, *, now: datetime
) -> tuple[float, list[float]]:
    """This week's outgoing total and the totals of the weeks before it.

    Weeks are rolling seven-day windows back from now, so "this week" is the
    last seven days rather than since Monday — a Sunday-night check would
    otherwise judge one day against a full week.
    """
    moment = _as_utc(now)
    rows = await _events(
        session, user_id, since=moment - timedelta(weeks=SPEND_BASELINE_WEEKS + 1), until=moment
    )
    buckets: dict[int, float] = {}
    for row in rows:
        features = row.features or {}
        if not is_spend(features):
            continue
        amount = _number(features.get("amount_kes"))
        if amount is None or amount <= 0:
            continue
        age = moment - _as_utc(row.occurred_at)
        week = int(age.total_seconds() // (7 * 24 * 3600))
        buckets[week] = buckets.get(week, 0.0) + amount
    this_week = buckets.get(0, 0.0)
    earlier = [buckets[w] for w in sorted(buckets) if w > 0 and buckets[w] > 0]
    return this_week, earlier


def position_from(rows: Sequence[ContextEvent]) -> Position:
    """The latest balance and the latest Fuliza state, each from the last row that carried it."""
    position = Position()
    for row in rows:  # ascending: later rows overwrite
        features = row.features or {}
        balance = _number(features.get("balance_kes"))
        if balance is not None:
            position.balance_kes = balance
            position.balance_at = _as_utc(row.occurred_at)
        outstanding = _number(features.get("fuliza_outstanding_kes"))
        if outstanding is not None:
            position.fuliza_outstanding_kes = outstanding
            due = features.get("fuliza_due")
            position.fuliza_due = str(due) if due else None
        # A Fuliza draw means the balance is exhausted, whatever an older
        # message said it was.
        if features.get("kind") == "fuliza" and _number(features.get("amount_kes")):
            position.balance_kes = 0.0
            position.balance_at = _as_utc(row.occurred_at)
    return position


async def summary(session: AsyncSession, user_id: str, *, now: datetime | None = None) -> Summary:
    moment = _as_utc(now or datetime.now(UTC))
    rows = await _events(
        session, user_id, since=moment - timedelta(weeks=SPEND_BASELINE_WEEKS + 1), until=moment
    )
    this = Week()
    week_ago = moment - timedelta(days=7)
    for row in rows:
        features = row.features or {}
        if _as_utc(row.occurred_at) < week_ago:
            continue
        amount = _number(features.get("amount_kes")) or 0.0
        this.transactions += 1
        if features.get("direction") == "in":
            this.in_kes += amount
        elif is_spend(features):
            this.out_kes += amount
            kind = str(features.get("kind", "unknown"))
            this.by_kind[kind] = this.by_kind.get(kind, 0.0) + amount
    this_week, earlier = await weekly_totals(session, user_id, now=moment)
    this.out_kes = this_week
    last = rows[-1] if rows else None
    return Summary(
        position=position_from(rows),
        this_week=this,
        usual_week_out_kes=float(median(earlier))
        if len(earlier) >= SPEND_BASELINE_MIN_WEEKS
        else None,
        weeks_known=len(earlier),
        last_transaction=(
            {
                "at": _as_utc(last.occurred_at).isoformat(),
                **{
                    k: v
                    for k, v in (last.features or {}).items()
                    if k in ("amount_kes", "direction", "kind", "counterparty", "balance_kes")
                },
            }
            if last
            else None
        ),
    )
