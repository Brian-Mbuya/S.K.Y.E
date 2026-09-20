"""Two weeks of plausible signal history, so the rules have a baseline today.

    uv run python -m scripts.seed_v5_history            # write 28 days
    uv run python -m scripts.seed_v5_history --days 14
    uv run python -m scripts.seed_v5_history --purge    # remove every seeded row

Every v5 rule that compares "today" with "usual" — unusual drain, weekly
spend, known sockets, the patterns of phase 6 — is silent until it has a
usual to compare against, which takes weeks of real readings. This writes
those weeks: a battery that drains ~5 %/hr by day and charges at the hostel
overnight, a place that follows the timetable, screen sessions, and M-Pesa
spend of roughly KSh 1,200 a week in the shapes the parser produces.

Everything it writes is marked — ``device_id = "seed"``, ``features.seeded``
— and idempotent on its event ids, so it can be re-run or purged in one
command once real data has caught up. It never touches a real row.
"""

from __future__ import annotations

import argparse
import asyncio
import random
from datetime import UTC, datetime, time, timedelta
from typing import Any
from zoneinfo import ZoneInfo

from sqlalchemy import delete, select
from sqlalchemy.ext.asyncio import AsyncSession

from app.config import get_settings
from app.db import SessionLocal
from app.memory.recall import user_timezone
from app.models import ContextEvent, TimetableEvent

SEED_DEVICE = "seed"


def _feat(**values: Any) -> dict[str, Any]:
    return {"seeded": True, **values}


async def _slots(session: AsyncSession, user_id: str) -> list[TimetableEvent]:
    return list(
        (
            await session.execute(
                select(TimetableEvent).where(
                    TimetableEvent.user_id == user_id, TimetableEvent.deleted_at.is_(None)
                )
            )
        )
        .scalars()
        .all()
    )


def _in_class(slots: list[TimetableEvent], local: datetime) -> bool:
    for slot in slots:
        if slot.weekday != local.weekday():
            continue
        if slot.start_time <= local.time() < slot.end_time:
            return True
    return False


def _place_for(slots: list[TimetableEvent], local: datetime, rng: random.Random) -> str:
    t = local.time()
    if t < time(6, 30) or t >= time(21, 0):
        return "HOSTEL"
    if _in_class(slots, local):
        return "LECTURE_HALL"
    # An hour either side of a class he is on campus; some afternoons the library.
    for slot in slots:
        if slot.weekday != local.weekday():
            continue
        start = datetime.combine(local.date(), slot.start_time)
        end = datetime.combine(local.date(), slot.end_time)
        naive = local.replace(tzinfo=None)
        if start - timedelta(hours=1) <= naive < end + timedelta(hours=1):
            return "CAMPUS"
    if local.weekday() < 5 and time(14, 0) <= t < time(17, 0) and rng.random() < 0.4:
        return "LIBRARY"
    return "HOSTEL"


def build(
    *,
    user_id: str,
    zone: ZoneInfo,
    slots: list[TimetableEvent],
    days: int,
    now: datetime,
    rng: random.Random,
) -> list[ContextEvent]:
    events: list[ContextEvent] = []
    start = (now.astimezone(zone) - timedelta(days=days)).replace(
        hour=0, minute=0, second=0, microsecond=0
    )
    pct = 100.0
    charging = True
    full_since: datetime | None = None
    last_place: str | None = None
    balance = 1800.0
    weekly_out = 0.0
    week_index = -1
    moment = start
    # Stop two hours short of now, so the phone's own latest readings — not
    # these — are what the reducer calls the current situation.
    end = now.astimezone(zone) - timedelta(hours=2)
    stamp = 0
    while moment < end:
        stamp += 1
        local = moment
        t = local.time()
        asleep = t >= time(23, 0) or t < time(7, 0)
        place = _place_for(slots, local, rng)
        # --- battery: on the charger overnight at the hostel, draining by day.
        if asleep and place == "HOSTEL":
            charging = True
        elif charging and t >= time(7, 0):
            charging = False
        rate = 0.0
        if charging:
            pct = min(100.0, pct + 8.0)
            if pct >= 100.0 and full_since is None:
                full_since = local
        else:
            full_since = None
            base = 6.5 if _in_class(slots, local) else 4.5
            rate = max(1.0, rng.gauss(base, 1.2))
            pct = max(2.0, pct - rate / 4.0)
            if pct < 12.0 and place in ("HOSTEL", "LIBRARY"):
                charging = True  # he plugs in when he can
        device: dict[str, Any] = {"battery_pct": int(pct), "charging": charging}
        device["drain_pct_per_hour"] = 0.0 if charging else round(rate, 1)
        if charging and full_since is not None and pct >= 100.0:
            device["plugged_full_minutes"] = int((local - full_since).total_seconds() // 60)
        events.append(
            ContextEvent(
                user_id=user_id,
                event_id=f"seed-device-{stamp}",
                device_id=SEED_DEVICE,
                source="device",
                type="battery",
                occurred_at=local.astimezone(UTC),
                features=_feat(**device),
            )
        )
        # --- place, published on every reading like the phone does.
        events.append(
            ContextEvent(
                user_id=user_id,
                event_id=f"seed-place-{stamp}",
                device_id=SEED_DEVICE,
                source="place",
                type="place",
                occurred_at=local.astimezone(UTC),
                features=_feat(place=place),
            )
        )
        last_place = place
        # --- screen: off while asleep, sessions by day.
        screen_on = not asleep and rng.random() < (0.35 if _in_class(slots, local) else 0.55)
        screen: dict[str, Any] = {"screen_on": screen_on}
        if screen_on:
            screen["screen_on_minutes"] = int(max(1, rng.gauss(25, 20)))
            screen["screen_minutes_30m"] = int(rng.uniform(5, 30))
            screen["social_screen_minutes_30m"] = int(rng.uniform(0, 20))
        events.append(
            ContextEvent(
                user_id=user_id,
                event_id=f"seed-screen-{stamp}",
                device_id=SEED_DEVICE,
                source="screen",
                type="screen",
                occurred_at=local.astimezone(UTC),
                features=_feat(**screen),
            )
        )
        # --- money: a few transactions a day, KSh ~1,200 a week; pocket money
        # arrives on Mondays and the balance never goes negative.
        this_week = (local.date() - start.date()).days // 7
        if this_week != week_index:
            week_index = this_week
            weekly_out = 0.0
        if local.weekday() == 0 and t == time(8, 0):
            amount = round(rng.uniform(1200, 2200), 0)
            balance += amount
            events.append(
                ContextEvent(
                    user_id=user_id,
                    event_id=f"seed-mpesa-in-{stamp}",
                    device_id=SEED_DEVICE,
                    source="finance",
                    type="mpesa",
                    occurred_at=local.astimezone(UTC),
                    privacy_class="financial",
                    features=_feat(
                        amount_kes=amount,
                        direction="in",
                        kind="receive",
                        counterparty="MUM",
                        balance_kes=round(balance, 2),
                        txn_code=f"SEED{stamp:06d}",
                    ),
                )
            )
        if not asleep and rng.random() < 0.045 and balance > 60:
            kind = rng.choices(
                ["buygoods", "send", "airtime", "paybill", "withdraw"],
                weights=[45, 25, 15, 10, 5],
            )[0]
            typical = {"buygoods": 120, "send": 250, "airtime": 50, "paybill": 400, "withdraw": 500}
            amount = float(max(10, int(rng.gauss(typical[kind], typical[kind] * 0.4))))
            amount = min(amount, balance - 20)
            fee = 0.0 if kind in ("buygoods", "airtime") else round(min(amount * 0.02, 33.0), 2)
            balance -= amount + fee
            weekly_out += amount
            events.append(
                ContextEvent(
                    user_id=user_id,
                    event_id=f"seed-mpesa-out-{stamp}",
                    device_id=SEED_DEVICE,
                    source="finance",
                    type="mpesa",
                    occurred_at=local.astimezone(UTC),
                    privacy_class="financial",
                    features=_feat(
                        amount_kes=amount,
                        direction="out",
                        kind=kind,
                        counterparty={
                            "buygoods": "CAMPUS CAFE",
                            "send": "JOHN K",
                            "airtime": "Safaricom",
                            "paybill": "KPLC",
                            "withdraw": "AGENT 12345",
                        }[kind],
                        fee_kes=fee,
                        balance_kes=round(balance, 2),
                        txn_code=f"SEED{stamp:06d}",
                    ),
                )
            )
        moment += timedelta(minutes=15)
    assert last_place is not None
    return events


async def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--days", type=int, default=28)
    parser.add_argument("--purge", action="store_true", help="delete every seeded row and stop")
    parser.add_argument("--seed", type=int, default=5)
    args = parser.parse_args()
    settings = get_settings()
    user_id = settings.jarvis_user_id

    async with SessionLocal() as session:
        if args.purge:
            result = await session.execute(
                delete(ContextEvent).where(
                    ContextEvent.user_id == user_id, ContextEvent.device_id == SEED_DEVICE
                )
            )
            await session.commit()
            print(f"purged {getattr(result, 'rowcount', '?')} seeded rows")
            return
        zone = ZoneInfo(await user_timezone(session, user_id))
        slots = await _slots(session, user_id)
        existing = set(
            (
                await session.execute(
                    select(ContextEvent.event_id).where(
                        ContextEvent.user_id == user_id, ContextEvent.device_id == SEED_DEVICE
                    )
                )
            )
            .scalars()
            .all()
        )
        rows = build(
            user_id=user_id,
            zone=zone,
            slots=slots,
            days=args.days,
            now=datetime.now(UTC),
            rng=random.Random(args.seed),
        )
        fresh = [row for row in rows if row.event_id not in existing]
        session.add_all(fresh)
        await session.commit()
        by_source: dict[str, int] = {}
        for row in fresh:
            by_source[row.source] = by_source.get(row.source, 0) + 1
        print(
            f"seeded {len(fresh)} rows over {args.days} days "
            f"({', '.join(f'{k} {v}' for k, v in sorted(by_source.items()))}); "
            f"{len(rows) - len(fresh)} already there. Timetable slots used: {len(slots)}."
        )


if __name__ == "__main__":
    asyncio.run(main())
