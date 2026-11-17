"""Export Brian's REAL message labels for the Skye-reader fine-tune (2026-11-16).

Writes JSONL to stdout, one line per labelled message, in the shape
`research/mvp-model/make_dataset.py --labels` reads. NEVER commit the output:
it is his real messages. Redirect it to a file outside the repo, e.g.

    cd server && uv run python -m scripts.export_real_labels > B:\\Skye\\exports\\real-labels.jsonl

Two sources, tagged in "source":
- "verdict": his Accept on a card made from the Dell's reading (learned.py). Human-confirmed.
  Ignored cards are left out: "not useful" is not the same as "fyi".
- "agree": the phone model and the P4 teacher read the line the same way at >= 0.6. Two models
  agreeing is a weaker signal than his tap, so it is kept separate and can be filtered.

Only kinds whose reading needs no unit/date/time are exported (task, ask, fyi, noise): for the
others the stored labels carry no fields, and a target with nulls would teach the reader to drop
the clock from a class move. A summary goes to stderr (counts only, no text).
"""

from __future__ import annotations

import asyncio
import json
import sys
from collections import Counter

from sqlalchemy import select

FIELDLESS = {"task", "ask", "fyi", "noise"}


async def main() -> int:
    from app.config import get_settings
    from app.db import SessionLocal
    from app.messages import learned
    from app.models import PhoneReading

    user = get_settings().jarvis_user_id
    seen: set[str] = set()
    counts: Counter[str] = Counter()
    out = sys.stdout

    async with SessionLocal() as session:
        for row in await learned.load(session, user):
            if not row.get("accepted"):
                continue
            kind = str(row.get("kind", ""))
            text = str(row.get("text", "")).strip()
            if kind not in FIELDLESS or not text or text in seen:
                continue
            seen.add(text)
            counts[f"verdict:{kind}"] += 1
            out.write(
                json.dumps(
                    {
                        "id": f"real-{row.get('message_id')}",
                        "source": "verdict",
                        "text": text,
                        "chat": row.get("chat") or "chat",
                        "group": True,
                        "sender": None,
                        "now": row.get("at"),
                        "kind": kind,
                    },
                    ensure_ascii=False,
                )
                + "\n"
            )

        readings = (
            (
                await session.execute(
                    select(PhoneReading).where(
                        PhoneReading.user_id == user,
                        PhoneReading.teacher_kind.is_not(None),
                    )
                )
            )
            .scalars()
            .all()
        )
        for r in readings:
            kind = (r.teacher_kind or "").lower()
            if kind != (r.phone_kind or "").lower() or kind not in FIELDLESS:
                continue
            if (r.teacher_confidence or 0.0) < 0.6 or r.text.strip() in seen:
                continue
            seen.add(r.text.strip())
            counts[f"agree:{kind}"] += 1
            out.write(
                json.dumps(
                    {
                        "id": f"real-{r.line_id}",
                        "source": "agree",
                        "text": r.text.strip(),
                        "chat": r.conversation or "chat",
                        "group": bool(r.is_group),
                        "sender": r.sender,
                        "now": r.said_at,
                        "kind": kind,
                    },
                    ensure_ascii=False,
                )
                + "\n"
            )

    print(f"exported {sum(counts.values())}: {dict(sorted(counts.items()))}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
