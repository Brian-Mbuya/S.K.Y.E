"""Free-window computation: the day minus everything already spoken for.

Pure functions over intervals. No database, no clock of their own — the caller
supplies ``now``, so a test can plan a Tuesday in March without waiting for one.

Arithmetic is done on timezone-aware instants but *derived* from local wall
clock, because "sleep at 23:30" is a statement about the user's evening, not
about UTC. Building the day from local midnight means a DST change moves the
boundary with the clock instead of stranding an hour.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date as date_cls
from datetime import datetime, time, timedelta
from zoneinfo import ZoneInfo

from app.planner.weights import DayShape

Interval = tuple[datetime, datetime]


@dataclass(frozen=True)
class Busy:
    """Something already occupying part of the day."""

    start: datetime
    end: datetime
    # What it is, so a plan can explain which class displaced a block.
    label: str = ""


def _at(day: date_cls, clock: time, zone: ZoneInfo) -> datetime:
    return datetime.combine(day, clock, tzinfo=zone)


def waking_span(day: date_cls, zone: ZoneInfo, shape: DayShape) -> Interval:
    """The part of ``day`` the planner may touch at all.

    A sleep time earlier than the wake time means the user is up past midnight,
    so the span runs into the next calendar day rather than inverting.
    """
    start = _at(day, shape.wake_at, zone)
    end = _at(day, shape.sleep_at, zone)
    if end <= start:
        end = _at(day + timedelta(days=1), shape.sleep_at, zone)
    return start, end


def merge(intervals: list[Interval]) -> list[Interval]:
    """Collapse overlapping and touching intervals into a minimal cover."""
    if not intervals:
        return []
    ordered = sorted(intervals, key=lambda i: i[0])
    merged = [ordered[0]]
    for start, end in ordered[1:]:
        last_start, last_end = merged[-1]
        if start <= last_end:
            merged[-1] = (last_start, max(last_end, end))
        else:
            merged.append((start, end))
    return merged


def subtract(span: Interval, blocked: list[Interval]) -> list[Interval]:
    """What remains of ``span`` once every blocked interval is removed."""
    span_start, span_end = span
    if span_end <= span_start:
        return []
    free: list[Interval] = []
    cursor = span_start
    for start, end in merge(blocked):
        if end <= cursor or start >= span_end:
            continue
        if start > cursor:
            free.append((cursor, min(start, span_end)))
        cursor = max(cursor, end)
        if cursor >= span_end:
            break
    if cursor < span_end:
        free.append((cursor, span_end))
    return [(s, e) for s, e in free if e > s]


def free_windows(
    day: date_cls,
    zone: ZoneInfo,
    *,
    busy: list[Busy],
    shape: DayShape,
    now: datetime | None = None,
) -> list[Interval]:
    """The windows available for study on ``day``, longest-usable first in time order.

    Classes are padded by ``class_buffer_minutes`` on both sides. Anything
    already in the past is dropped rather than scheduled — a plan that asks you
    to have studied at 09:00 when it is 14:00 is not a plan.
    """
    span_start, span_end = waking_span(day, zone, shape)
    if now is not None and now > span_start:
        span_start = now
    if span_start >= span_end:
        return []

    buffer = timedelta(minutes=shape.class_buffer_minutes)
    blocked = [(item.start - buffer, item.end + buffer) for item in busy]

    windows = subtract((span_start, span_end), blocked)
    floor = timedelta(minutes=shape.min_block_minutes)
    return [(s, e) for s, e in windows if e - s >= floor]


def total_minutes(windows: list[Interval]) -> int:
    return int(sum((e - s).total_seconds() for s, e in windows) // 60)


def slice_window(
    window: Interval, minutes: int, *, shape: DayShape
) -> tuple[Interval, Interval | None]:
    """Take ``minutes`` off the front of a window, with a break after it.

    Returns the block and whatever is left of the window, or ``None`` when the
    remainder is too short to be worth offering.
    """
    start, end = window
    block_end = min(start + timedelta(minutes=minutes), end)
    remainder_start = block_end + timedelta(minutes=shape.break_minutes)
    if remainder_start >= end or (end - remainder_start) < timedelta(
        minutes=shape.min_block_minutes
    ):
        return (start, block_end), None
    return (start, block_end), (remainder_start, end)
