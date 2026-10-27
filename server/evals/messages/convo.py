# ruff: noqa: E501  (markdown tables are kept on one line each)
"""Plans read from a whole one-to-one chat (2026-10-27): the conversation slice.

    uv run python -m evals.messages.convo validate
    uv run python -m evals.messages.convo score <readings.jsonl> --name "<reader>" [--blind]

`shared/evals/messages/convo.jsonl` holds short synthetic chats, each with the plan (a day, a clock)
that a person reading the whole chat would put in his week, or null when there is none. A line
`from` "me" is Brian's own: Android's notifications never show it, so a reader that only hears
notifications sees `visible(case, mine=False)`. `--blind` scores what such a reader could reach at
best, so the gap his own lines make is a number, not a guess.

A readings file has one JSON line per case: {"id": "c01", "plan": {"date": "2026-10-13", "time": "10:00"}}
or {"id": "c05", "plan": null}. A time within 30 minutes of the expected one counts ("in an hour").
"""

from __future__ import annotations

import argparse
import json
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[3]
SET = ROOT / "shared" / "evals" / "messages" / "convo.jsonl"
ANY = "*"
SLACK_MIN = 30


@dataclass(frozen=True)
class Chat:
    id: str
    split: str
    chat: str
    now: str
    lines: tuple[dict[str, str], ...]
    plan: dict[str, str] | None
    notes: str = ""


def load(path: Path = SET) -> list[Chat]:
    out = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        if not raw.strip():
            continue
        o = json.loads(raw)
        out.append(
            Chat(
                o["id"],
                o["split"],
                o["chat"],
                o["now"],
                tuple(o["lines"]),
                o["expect"]["plan"],
                o.get("notes", ""),
            )
        )
    return out


def visible(c: Chat, mine: bool = True) -> list[dict[str, str]]:
    """The lines a reader gets: all of them, or only the other person's (what notifications show)."""
    return [ln for ln in c.lines if mine or ln["from"] != "me"]


def reachable(c: Chat) -> bool:
    """Whether a reader without his own lines could still find the plan: its clock (or its day, when
    no clock is expected) must be said by the other person."""
    if c.plan is None:
        return True
    return c.plan.get("by") != "me"


def _minutes(hhmm: str) -> int:
    h, m = hhmm.split(":")[:2]
    return int(h) * 60 + int(m)


def plan_right(want: dict[str, str] | None, got: dict[str, Any] | None) -> tuple[bool, bool, bool]:
    """(kind right: a plan or none as wanted, date right, time right)."""
    if want is None:
        return got is None, True, True
    if got is None:
        return False, False, False
    date_ok = want["date"] == ANY or str(got.get("date", ""))[:10] == want["date"]
    t = want.get("time", ANY)
    if t == ANY:
        time_ok = True
    else:
        g = got.get("time")
        time_ok = bool(g) and abs(_minutes(str(g)[:5]) - _minutes(t)) <= SLACK_MIN
    return True, date_ok, time_ok


def problems(chats: list[Chat]) -> list[str]:
    out = []
    ids = [c.id for c in chats]
    if len(set(ids)) != len(ids):
        out.append("duplicate ids")
    for c in chats:
        if c.split not in ("dev", "heldout"):
            out.append(f"{c.id}: split {c.split!r}")
        if not c.lines:
            out.append(f"{c.id}: no lines")
        if c.plan is not None and not {"date", "time", "by"} <= set(c.plan):
            out.append(f"{c.id}: a plan needs date, time and by")
    return out


def table(
    name: str, chats: list[Chat], got: dict[str, dict[str, Any] | None], blind: bool = False
) -> str:
    rows = []
    for split in ("heldout", "all"):
        cs = [c for c in chats if split == "all" or c.split == split]
        plans = [c for c in cs if c.plan is not None]
        found = sum(1 for c in plans if got.get(c.id) is not None)
        whole = sum(1 for c in plans if all(plan_right(c.plan, got.get(c.id))))
        false_plans = sum(1 for c in cs if c.plan is None and got.get(c.id) is not None)
        right = sum(1 for c in cs if all(plan_right(c.plan, got.get(c.id))))
        out_of_reach = sum(1 for c in plans if not reachable(c))
        rows.append(
            f"| {split} | {right}/{len(cs)} | {found}/{len(plans)} | {whole}/{len(plans)} | {false_plans} | {out_of_reach} |"
        )
    misses = [
        f"- {c.id} [{c.split}] want {c.plan and {k: c.plan[k] for k in ('date', 'time')}} got {got.get(c.id)} — {c.notes}"
        for c in chats
        if not all(plan_right(c.plan, got.get(c.id)))
    ]
    return "\n".join(
        [
            f"## {name}{' (notifications only: his lines hidden)' if blind else ''}",
            "",
            "| | chats right | plans found | plans right (day and clock) | false plans | plans only his own lines hold |",
            "|---|---|---|---|---|---|",
            *rows,
            "",
            "<details><summary>Misses</summary>",
            "",
            *misses,
            "",
            "</details>",
            "",
        ]
    )


def readings_from(path: Path) -> dict[str, dict[str, Any] | None]:
    out: dict[str, dict[str, Any] | None] = {}
    for raw in path.read_text(encoding="utf-8").splitlines():
        if raw.strip():
            o = json.loads(raw)
            out[o["id"]] = o.get("plan")
    return out


def main() -> int:
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("validate")
    s = sub.add_parser("score")
    s.add_argument("readings", type=Path)
    s.add_argument("--name", required=True)
    s.add_argument("--blind", action="store_true")
    args = ap.parse_args()
    chats = load()
    if args.cmd == "validate":
        found = problems(chats)
        for p in found:
            print("  !", p)
        plans = [c for c in chats if c.plan]
        print(
            f"{len(chats)} chats, {len(plans)} plans, {sum(not reachable(c) for c in plans)} only in his own lines, {len(found)} problems"
        )
        return 1 if found else 0
    print(table(args.name, chats, readings_from(args.readings), args.blind))
    return 0


if __name__ == "__main__":
    sys.exit(main())
