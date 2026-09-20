"""Money, read back: what he has, what went out this week, against his usual."""

from __future__ import annotations

from typing import Annotated, Any

from fastapi import APIRouter, Depends
from sqlalchemy.ext.asyncio import AsyncSession

from app.auth.jwt import get_current_user_id
from app.db import get_session
from app.finance.service import summary
from app.memory.recall import user_timezone

router = APIRouter(prefix="/finance", tags=["finance"])

UserId = Annotated[str, Depends(get_current_user_id)]
Db = Annotated[AsyncSession, Depends(get_session)]


@router.get("/summary")
async def finance_summary(user_id: UserId, session: Db) -> dict[str, Any]:
    """The position and this week, as arithmetic over the parsed messages.

    ``effective_kes`` is the balance minus what Fuliza is owed — the number
    that answers "can I pay for this". Nothing here is advice; it is the
    ledger said plainly, which is what advice would need first.
    """
    from zoneinfo import ZoneInfo

    report = await summary(session, user_id)
    zone = ZoneInfo(await user_timezone(session, user_id))
    position = report.position
    return {
        "balance_kes": position.balance_kes,
        "balance_at": position.balance_at.astimezone(zone).isoformat()
        if position.balance_at
        else None,
        "fuliza_outstanding_kes": position.fuliza_outstanding_kes,
        "fuliza_due": position.fuliza_due,
        "effective_kes": position.effective_kes,
        "week": {
            "out_kes": round(report.this_week.out_kes, 2),
            "in_kes": round(report.this_week.in_kes, 2),
            "transactions": report.this_week.transactions,
            "by_kind": {
                k: round(v, 2)
                for k, v in sorted(report.this_week.by_kind.items(), key=lambda p: -p[1])
            },
        },
        "usual_week_out_kes": round(report.usual_week_out_kes, 2)
        if report.usual_week_out_kes is not None
        else None,
        "weeks_known": report.weeks_known,
        "last_transaction": report.last_transaction,
    }
