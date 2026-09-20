"""The university's timetable PDF, read without a model.

Chuka prints a "SCHEDULED TIMETABLE REPORT": a ruled grid with the days down
one side and the teaching slots (07:00–10:00, 10:00–13:00, 13:00–16:00,
16:00–19:00) across the top, and in each cell the unit code, the venue and the
lecturer. That is a table, and a table is read by geometry, not by asking a
language model to guess at it — so this module is pure and deterministic, and
the phone's import runs in the time it takes to open the file.

Two readers, tried in order:

1. **The grid.** PyMuPDF finds the ruled tables; the header row (or column)
   that holds the time ranges says which axis is time, the day names say which
   axis is the day, and every remaining cell with a unit code in it is a class.
   Merged day cells (one label spanning several rows) are carried forward.
   The real report prints the day as a **section header above each table
   block** rather than as a left-hand cell, so a table with no day column
   takes its day from the nearest text block above it on the page; and its
   first column is the **venue**, one room per row, with the cell holding
   the unit code and the lecturer — so a venue column, when the header names
   one, is the venue of every class in that row.
2. **The lines.** A timetable exported without rules, or one line per class,
   is read from the text: a day name sets the day, and a line is a class only
   when it carries its own time range, or directly follows one. A slot never
   survives past the first class that uses it — a stale slot is how every
   class once imported as 16:00–19:00.

Anything the readers could not place is returned as ``unparsed`` so the owner
sees what was skipped rather than discovering it in November.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from datetime import time
from typing import Any

import pymupdf

from app.academics.schemas import TimetableRow

WEEKDAYS: dict[str, int] = {
    "monday": 0,
    "mon": 0,
    "tuesday": 1,
    "tue": 1,
    "tues": 1,
    "wednesday": 2,
    "wed": 2,
    "thursday": 3,
    "thu": 3,
    "thur": 3,
    "thurs": 3,
    "friday": 4,
    "fri": 4,
    "saturday": 5,
    "sat": 5,
    "sunday": 6,
    "sun": 6,
}

_DAY = re.compile(
    r"^\s*(" + "|".join(sorted(WEEKDAYS, key=len, reverse=True)) + r")\b\.?\s*$",
    re.IGNORECASE,
)
# "07:00-10:00", "7.00 – 10.00", "0700-1000", "7:00 AM to 10:00 AM".
_TIME_RANGE = re.compile(
    r"(\d{1,2})[:.]?(\d{2})\s*(am|pm)?\s*(?:-|–|—|to)\s*(\d{1,2})[:.]?(\d{2})\s*(am|pm)?",
    re.IGNORECASE,
)
# "COSC 434", "COSC434", "COSC-434", "ACMP 446B": four letters, three digits.
# Exactly four, because the venues print as three ("BSR401", "BSL303") and a
# reader that took those for units would file every class in a room.
_UNIT = re.compile(r"\b([A-Z]{4})\s?-?\s?(\d{3}[A-Z]?)\b")
_TITLE_NOISE = re.compile(r"^(unit|course|code|venue|lecturer|room|day|time)s?\b", re.IGNORECASE)
# The header of a venue column: "Venue", "Room", "Hall".
_VENUE_HEADER = re.compile(r"^\s*(venue|room|hall|location)s?\s*$", re.IGNORECASE)
# Page furniture that PyMuPDF folds into the last cell of a block.
_FOOTER_NOISE = re.compile(
    r"^(page\s+\d+|total scheduled entries.*|printed.*|generated.*|\d{1,2}/\d{1,2}/\d{2,4}.*)$",
    re.IGNORECASE,
)
# A room reads as a short code: "BSR401", "SRP R403", "SRP B01A", "LT3", "Lab 2".
_ROOM = re.compile(
    r"^(?:[A-Z]{2,5}\s?)?(?:[A-Z]{1,3}\s?)?\d{1,4}[A-Z]?$|^(?:lt|lab|room|hall|theatre|theater)\s*\w*$",
    re.IGNORECASE,
)
# A person reads as two or more capitalised words, perhaps with a title.
_PERSON = re.compile(
    r"^(?:(?:dr|mr|mrs|ms|prof|eng)\.?\s+)?[A-Z][a-z'\-]+(?:\s+[A-Z][A-Za-z'\-]+)+\.?$"
)
# A day name anywhere in a section header ("MONDAY", "Day: Monday", "MONDAY (Wk 1-13)").
_DAY_ANYWHERE = re.compile(
    r"\b(" + "|".join(sorted(WEEKDAYS, key=len, reverse=True)) + r")\b", re.IGNORECASE
)
# How far above a table its day header may sit. The page title is further.
_HEADER_REACH = 80.0


@dataclass
class ParsedTimetable:
    rows: list[TimetableRow]
    unparsed: list[str] = field(default_factory=list)
    reader: str = "none"


def parse_time_range(text: str) -> tuple[time, time] | None:
    match = _TIME_RANGE.search(text)
    if match is None:
        return None
    sh, sm, sp, eh, em, ep = match.groups()
    start = _clock(int(sh), int(sm), sp)
    end = _clock(int(eh), int(em), ep)
    if start is None or end is None or end <= start:
        return None
    return start, end


def _clock(hour: int, minute: int, meridiem: str | None) -> time | None:
    if meridiem:
        meridiem = meridiem.lower()
        if hour == 12:
            hour = 0
        if meridiem == "pm":
            hour += 12
    if hour > 23 or minute > 59:
        return None
    return time(hour, minute)


def parse_day(text: str) -> int | None:
    match = _DAY.match(text)
    return WEEKDAYS[match.group(1).lower()] if match else None


def parse_cell(text: str) -> list[tuple[str, str, str]]:
    """Every (unit code, venue, lecturer) in one grid cell.

    The venue is what follows the code on its line, or the next line; the
    lecturer is whatever else remains. A cell can hold two classes (a split
    group), so the text is cut at every unit code.
    """
    lines = [line.strip() for line in text.replace("\r", "\n").split("\n") if line.strip()]
    flat = " ".join(lines)
    matches = list(_UNIT.finditer(flat))
    if not matches:
        return []
    found: list[tuple[str, str, str]] = []
    for index, match in enumerate(matches):
        code = f"{match.group(1)} {match.group(2)}"
        stop = matches[index + 1].start() if index + 1 < len(matches) else len(flat)
        remainder = flat[match.end() : stop].strip(" -–—:;,|")
        venue, lecturer = _split_venue(remainder, lines)
        found.append((code, venue, lecturer))
    return found


def looks_like_room(text: str) -> bool:
    return bool(_ROOM.match(text.strip()))


def looks_like_person(text: str) -> bool:
    return bool(_PERSON.match(text.strip()))


def _split_venue(remainder: str, lines: list[str]) -> tuple[str, str]:
    """The venue and the lecturer, told apart by shape rather than by order.

    The real report prints the lecturer *above* the room, and a reader that
    took "the first line after the code" for the venue filed every class
    under a person's name. A room is a short code; a person is two or more
    capitalised words; page furniture is neither and is dropped.
    """
    if not remainder:
        return "", ""
    fragments = [line for line in lines if line and line in remainder]
    if not fragments:
        fragments = [remainder]
    fragments = [f.strip(" -–—:;,|") for f in fragments]
    fragments = [
        f for f in fragments if f and not _FOOTER_NOISE.match(f) and not _TITLE_NOISE.match(f)
    ]
    rooms = [f for f in fragments if looks_like_room(f)]
    people = [f for f in fragments if looks_like_person(f) and not looks_like_room(f)]
    if rooms or people:
        venue = rooms[0] if rooms else ""
        lecturer = " ".join(people)
        # Whatever is neither a room nor a person goes with the venue if there
        # is none, else with the lecturer — it is more likely an annex line.
        rest = [f for f in fragments if f not in rooms and f not in people]
        if rest and not venue:
            venue = rest[0]
        elif rest:
            lecturer = " ".join([lecturer, *rest]).strip()
        return venue[:255], lecturer[:255]
    if len(fragments) >= 2:
        return fragments[0][:255], " ".join(fragments[1:])[:255]
    words = " ".join(fragments).split()
    # No line structure survived: a venue is short ("SRP R403", "BSL303");
    # more than three words means a name followed it.
    if len(words) > 3:
        return " ".join(words[:2])[:255], " ".join(words[2:])[:255]
    return " ".join(words)[:255], ""


def day_in_text(text: str) -> int | None:
    """The first day name in a run of text, or None."""
    match = _DAY_ANYWHERE.search(text)
    return WEEKDAYS[match.group(1).lower()] if match else None


def day_above(blocks: list[tuple[Any, ...]], bbox: tuple[float, float, float, float]) -> int | None:
    """The day printed as a section header just above a table.

    ``blocks`` are PyMuPDF text blocks ``(x0, y0, x1, y1, text, no, type)``.
    The nearest one that ends above the table's top edge, overlaps it
    horizontally, sits within reach and names a day is the header for that
    whole table.
    """
    x0, top, x1, _ = bbox
    best: tuple[float, int] | None = None
    for block in blocks:
        if len(block) < 5 or (len(block) > 6 and block[6] != 0):
            continue
        bx0, bx1, by1, text = float(block[0]), float(block[2]), float(block[3]), str(block[4])
        if by1 > top + 2 or top - by1 > _HEADER_REACH:
            continue
        if bx1 < x0 or bx0 > x1:
            continue
        day = day_in_text(text)
        if day is None:
            continue
        if best is None or by1 > best[0]:
            best = (by1, day)
    return best[1] if best else None


def _rows_from_grid(
    table: list[list[str | None]], semester: str, tz: str, *, day_hint: int | None = None
) -> tuple[list[TimetableRow], list[str]] | None:
    cells = [[(cell or "").strip() for cell in row] for row in table]
    if not cells or not cells[0]:
        return None
    width = max(len(row) for row in cells)
    cells = [row + [""] * (width - len(row)) for row in cells]

    # The header is the first row holding at least two time ranges — it may
    # sit under a title row. If the times run down a column instead, the grid
    # is transposed (days across, times down) and is flipped before reading.
    header = _header_row(cells)
    if header is None:
        flipped = [list(column) for column in zip(*cells, strict=False)]
        header = _header_row(flipped)
        if header is None:
            return None
        cells = flipped

    slots: dict[int, tuple[time, time]] = {}
    venue_column: int | None = None
    for index, label in enumerate(cells[header]):
        rng = parse_time_range(label)
        if rng:
            slots[index] = rng
        elif _VENUE_HEADER.match(label):
            venue_column = index

    rows: list[TimetableRow] = []
    unparsed: list[str] = []
    # No day column? The section header above the table is the day for the
    # whole block. A day cell inside the table still overrides it.
    day: int | None = day_hint
    for line in cells[header + 1 :]:
        row_venue = line[venue_column].strip() if venue_column is not None else ""
        for index, cell in enumerate(line):
            if not cell:
                continue
            if index == venue_column:
                continue
            if index not in slots:
                found_day = parse_day(cell)
                if found_day is not None:
                    day = found_day
                elif parse_time_range(cell) is None and not _TITLE_NOISE.match(cell):
                    # A day cell can carry the day and more ("Monday\n(Wk 1-13)").
                    first = cell.split("\n", 1)[0]
                    found_day = parse_day(first)
                    if found_day is not None:
                        day = found_day
                    elif _UNIT.search(cell):
                        unparsed.append(cell)
                continue
            classes = parse_cell(cell)
            if not classes:
                if len(cell) > 1 and not _TITLE_NOISE.match(cell):
                    unparsed.append(cell)
                continue
            if day is None:
                unparsed.append(cell)
                continue
            start, end = slots[index]
            for code, venue, lecturer in classes:
                # The row's venue column wins; a room printed in the cell is
                # the fallback for reports that have no such column.
                if row_venue and not _FOOTER_NOISE.match(row_venue):
                    if venue and not looks_like_room(venue):
                        lecturer = " ".join(part for part in (venue, lecturer) if part)
                    venue = row_venue
                rows.append(
                    TimetableRow(
                        course_code=code,
                        semester=semester,
                        lecturer=lecturer,
                        weekday=day,
                        start_time=start,
                        end_time=end,
                        venue=venue,
                        tz=tz,
                    )
                )
    return rows, unparsed


def _header_row(cells: list[list[str]]) -> int | None:
    for index, row in enumerate(cells[:4]):
        if sum(1 for cell in row if parse_time_range(cell)) >= 2:
            return index
    return None


def _rows_from_lines(text: str, semester: str, tz: str) -> tuple[list[TimetableRow], list[str]]:
    rows: list[TimetableRow] = []
    unparsed: list[str] = []
    day: int | None = None
    # The slot a bare unit code on the *next* line belongs to: the cell of a
    # grid printed as lines ("13:00 - 16:00" / "COSC 434" / "SRP R403"). It is
    # spent by the first class that uses it and cleared by a day header, so
    # it can never be inherited by a class three days further down the page.
    pending_slot: tuple[time, time] | None = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line:
            continue
        # One class per line: "Mon 13:00-16:00 COSC 434 SRP R403".
        words = line.split(maxsplit=1)
        line_day = parse_day(words[0]) if words else None
        line_slot = parse_time_range(line)
        codes = parse_cell(line)
        if line_day is not None:
            day = line_day
            pending_slot = None
            if line_slot is None and not codes:
                continue
        if line_slot is not None and not codes:
            pending_slot = line_slot
            continue
        slot = line_slot or pending_slot
        pending_slot = None
        if not codes:
            # A short line right after a bare unit code is its venue, and the
            # one after that its lecturer — the grid's cell, printed as lines.
            if rows and line_day is None and line_slot is None and len(line.split()) <= 4:
                last = rows[-1]
                if not last.venue:
                    last.venue = line[:255]
                    continue
                if not last.lecturer and not _TITLE_NOISE.match(line):
                    last.lecturer = line[:255]
            continue
        if day is None or slot is None:
            # A unit code with no time of its own is not a class at a guessed
            # hour; it is something the owner should see.
            unparsed.append(line)
            continue
        for code, venue, lecturer in codes:
            # Strip the day and time from what the cell parser took as venue.
            venue = _TIME_RANGE.sub("", venue).strip(" -–—:;,|")
            rows.append(
                TimetableRow(
                    course_code=code,
                    semester=semester,
                    lecturer=lecturer,
                    weekday=day,
                    start_time=slot[0],
                    end_time=slot[1],
                    venue=venue,
                    tz=tz,
                )
            )
    return rows, unparsed


def _dedupe(rows: list[TimetableRow]) -> list[TimetableRow]:
    seen: set[tuple[str, int, time, time]] = set()
    kept: list[TimetableRow] = []
    for row in rows:
        key = (row.course_code, row.weekday, row.start_time, row.end_time)
        if key in seen:
            continue
        seen.add(key)
        kept.append(row)
    return kept


def parse_timetable_pdf(
    data: bytes, *, semester: str = "Unspecified", tz: str = "Africa/Nairobi"
) -> ParsedTimetable:
    """Read every class out of a timetable PDF. Pure; no network, no model."""
    document = pymupdf.open(stream=data, filetype="pdf")
    try:
        grid_rows: list[TimetableRow] = []
        grid_unparsed: list[str] = []
        text_pages: list[str] = []
        for page in document:
            text_pages.append(page.get_text("text"))
            try:
                tables: Any = page.find_tables()
            except Exception:  # pragma: no cover - PyMuPDF internals
                continue
            blocks: list[tuple[Any, ...]] = [tuple(b) for b in page.get_text("blocks")]
            for table in tables.tables:
                x0, y0, x1, y1 = (float(v) for v in table.bbox)
                hint = day_above(blocks, (x0, y0, x1, y1))
                result = _rows_from_grid(table.extract(), semester, tz, day_hint=hint)
                if result is None:
                    continue
                rows, unparsed = result
                grid_rows.extend(rows)
                grid_unparsed.extend(unparsed)
    finally:
        document.close()

    if grid_rows:
        return ParsedTimetable(_dedupe(grid_rows), grid_unparsed, reader="grid")
    rows, unparsed = _rows_from_lines("\n".join(text_pages), semester, tz)
    return ParsedTimetable(_dedupe(rows), unparsed, reader="lines" if rows else "none")
