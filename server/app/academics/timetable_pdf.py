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


# A header printed with bare hours: "7 To 10", "10 - 1", "4to7". Only ever read
# as a whole cell label, never inside running text, where "11-03" is a date.
_HOUR_RANGE = re.compile(
    r"^\s*(\d{1,2})\s*(am|pm)?\s*(?:-|–|—|to)\s*(\d{1,2})\s*(am|pm)?\s*$", re.IGNORECASE
)


def parse_slot_label(text: str) -> tuple[time, time] | None:
    """A column header's teaching slot: a full time range, or bare hours.

    Bare hours are read on the teaching day: 1–6 with no am/pm is the
    afternoon (a class at 4 is 16:00, never 04:00), and an end that is not
    after the start is past noon ("10 To 1" is 10:00–13:00, "4 To 7" is
    16:00–19:00).
    """
    full = parse_time_range(text)
    if full is not None:
        return full
    match = _HOUR_RANGE.match(text.replace("\n", " "))
    if match is None:
        return None
    sh, sp, eh, ep = match.groups()
    start_hour, end_hour = int(sh), int(eh)
    if sp is None and 1 <= start_hour <= 6:
        start_hour += 12
    start = _clock(start_hour, 0, sp)
    if start is None:
        return None
    if ep is None and end_hour <= 12 and end_hour <= start.hour:
        end_hour += 12
    end = _clock(end_hour % 24 if end_hour == 24 else end_hour, 0, ep)
    if end is None or end <= start:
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
    # A room can print like a unit: "COSC 434 / SRPR 403". Two codes and
    # nothing else in the cell is one class and its room, not a split group.
    if (
        len(matches) == 2
        and not flat[matches[0].end() : matches[1].start()].strip(" -–—:;,|")
        and not flat[matches[1].end() :].strip(" -–—:;,|")
    ):
        return [(f"{matches[0].group(1)} {matches[0].group(2)}", matches[1].group(0)[:255], "")]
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
        rng = parse_slot_label(label)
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
        if sum(1 for cell in row if parse_slot_label(cell)) >= 2:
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


# --- 3. The picture ------------------------------------------------------------
#
# A timetable saved as a picture inside a PDF (a screenshot, a phone "print to
# PDF" of an image) has no text at all, and both readers above find nothing.
# Tesseract reads the words with their boxes, and the grid is rebuilt from
# where they sit: day names mark the rows, slot labels mark the columns, and a
# unit code belongs to the day and slot it is nearest to. The header is often
# light text on a dark band, which a plain pass misses, so a second pass reads
# only light-on-dark text.

# What OCR prints for the digits of a unit code: "COSC 43S", "cosc 4O8".
_OCR_DIGIT = str.maketrans(
    {"O": "0", "o": "0", "D": "0", "I": "1", "l": "1", "|": "1", "S": "5", "B": "8"}
)
_OCR_UNIT = re.compile(r"\b([A-Za-z]{4})\s?-?\s?([0-9OoDIl|SB]{3})([A-Z]?)\b")
_OCR_DPI = 300
_OCR_MAX_SIDE = 4200


@dataclass
class _Word:
    x0: float
    y0: float
    x1: float
    y1: float
    text: str

    @property
    def cx(self) -> float:
        return (self.x0 + self.x1) / 2

    @property
    def cy(self) -> float:
        return (self.y0 + self.y1) / 2

    @property
    def height(self) -> float:
        return max(1.0, self.y1 - self.y0)


def _ocr_words(image: Any) -> list[_Word]:
    """Every word Tesseract sees, from a plain pass and a light-on-dark pass."""
    import pytesseract
    from PIL import ImageChops, ImageFilter, ImageOps

    gray = ImageOps.autocontrast(image.convert("L"))
    # Light text on a dark field: brighter than its blurred surroundings, on a
    # surround that is itself dark. Everything else goes white.
    surround = gray.filter(ImageFilter.GaussianBlur(30))
    brighter = ImageChops.subtract(gray, surround)
    dark_field = surround.point(lambda v: 255 if v < 160 else 0)
    light = ImageChops.multiply(brighter.point(lambda v: 255 if v > 40 else 0), dark_field)
    light = ImageOps.invert(light)

    words: list[_Word] = []
    for picture in (gray, light):
        data = pytesseract.image_to_data(
            picture, config="--psm 11", output_type=pytesseract.Output.DICT
        )
        for index, text in enumerate(data["text"]):
            text = str(text).strip()
            # Cell rules read as "|", "—", "_": not words, and they glue
            # neighbouring labels together ("Day | 7To10").
            if not any(ch.isalnum() for ch in text):
                continue
            left, top = float(data["left"][index]), float(data["top"][index])
            width, height = float(data["width"][index]), float(data["height"][index])
            words.append(_Word(left, top, left + width, top + height, text))
    return words


def _phrases(words: list[_Word]) -> list[_Word]:
    """Words joined into the runs a cell prints: "COSC" + "435", "10" + "To1"."""
    ordered = sorted(words, key=lambda w: (w.cy, w.x0))
    lines: list[list[_Word]] = []
    for word in ordered:
        for line in lines:
            last = line[-1]
            overlap = min(last.y1, word.y1) - max(last.y0, word.y0)
            if overlap > 0.5 * min(last.height, word.height):
                line.append(word)
                break
        else:
            lines.append([word])
    phrases: list[_Word] = []
    for line in lines:
        line.sort(key=lambda w: w.x0)
        run = [line[0]]
        for word in line[1:]:
            gap = word.x0 - run[-1].x1
            if gap < 1.2 * max(run[-1].height, word.height):
                run.append(word)
            else:
                phrases.append(_join(run))
                run = [word]
        phrases.append(_join(run))
    return phrases


def _join(run: list[_Word]) -> _Word:
    return _Word(
        min(w.x0 for w in run),
        min(w.y0 for w in run),
        max(w.x1 for w in run),
        max(w.y1 for w in run),
        " ".join(w.text for w in run),
    )


def _ocr_unit(text: str) -> str | None:
    match = _OCR_UNIT.search(text)
    if match is None:
        return None
    letters, digits, suffix = match.groups()
    digits = digits.translate(_OCR_DIGIT)
    if not digits.isdigit():
        return None
    return f"{letters.upper()} {digits}{suffix}"


def _ocr_venue(text: str) -> str:
    """A room as OCR printed it, with its usual misreads put back."""
    tokens = []
    for token in text.replace("$", "S").split():
        if any(ch.isdigit() for ch in token):
            # "BO1A": an O touching a digit is a zero.
            token = re.sub(r"O(?=\d)|(?<=\d)O", "0", token)
        tokens.append(token)
    return " ".join(tokens).strip(" -–—:;,|")[:255]


def _ocr_slot(text: str) -> tuple[time, time] | None:
    """A slot label as OCR printed it: "7T010" is "7 To 10"."""
    fixed = re.sub(r"(?<=\d)\s*T[o0O]\s*(?=\d)", " to ", text, flags=re.IGNORECASE)
    return parse_slot_label(fixed)


def _nearest(value: float, anchors: list[tuple[float, Any]]) -> tuple[float, Any] | None:
    return min(anchors, key=lambda anchor: abs(anchor[0] - value)) if anchors else None


def _rows_from_picture(
    phrases: list[_Word], semester: str, tz: str
) -> tuple[list[TimetableRow], list[str]]:
    days = [(p, d) for p in phrases if (d := parse_day(p.text.strip(" .:|"))) is not None]
    slots = [(p, r) for p in phrases if (r := _ocr_slot(p.text)) is not None]
    units = [(p, u) for p in phrases if (u := _ocr_unit(p.text)) is not None]
    # A room can print like a unit ("SRPR 403" under "COSC 434"): a code
    # sitting directly under another code in the same cell is its venue.
    units = [
        (p, u)
        for p, u in units
        if not any(
            q is not p and 0 <= p.y0 - q.y1 < 1.8 * q.height and p.x1 > q.x0 and p.x0 < q.x1
            for q, _ in units
        )
    ]
    if not units:
        return [], []
    if not days or len(slots) < 2:
        return [], [p.text for p, _ in units]

    # Which way the grid runs: days down the side, or across the top.
    day_rows = (max(p.cy for p, _ in days) - min(p.cy for p, _ in days)) >= (
        max(p.cx for p, _ in days) - min(p.cx for p, _ in days)
    )
    day_axis = [((p.cy if day_rows else p.cx), d) for p, d in days]
    slot_axis = [((p.cx if day_rows else p.cy), r) for p, r in slots]
    claimed = {id(p) for p, _ in [*days, *slots, *units]}

    rows: list[TimetableRow] = []
    unparsed: list[str] = []
    for phrase, code in units:
        day = _nearest(phrase.cy if day_rows else phrase.cx, day_axis)
        slot = _nearest(phrase.cx if day_rows else phrase.cy, slot_axis)
        if day is None or slot is None:
            unparsed.append(phrase.text)
            continue
        # The venue is printed under the code, in the same cell: below it,
        # within a couple of lines, and overlapping it across.
        width = phrase.x1 - phrase.x0
        below = [
            p
            for p in phrases
            if id(p) not in claimed
            and p.y0 >= phrase.y1 - 0.2 * phrase.height
            and p.y0 - phrase.y1 < 1.8 * phrase.height
            and p.x1 > phrase.x0 - 0.5 * width
            and p.x0 < phrase.x1 + 0.5 * width
        ]
        below.sort(key=lambda p: p.y0)
        venue = _ocr_venue(below[0].text) if below else ""
        lecturer = " ".join(p.text for p in below[1:2] if looks_like_person(p.text))
        start, end = slot[1]
        rows.append(
            TimetableRow(
                course_code=code,
                semester=semester,
                lecturer=lecturer[:255],
                weekday=day[1],
                start_time=start,
                end_time=end,
                venue=venue,
                tz=tz,
            )
        )
    return rows, unparsed


def _render(page: Any) -> Any:
    from PIL import Image

    longest = max(page.rect.width, page.rect.height) / 72.0
    dpi = min(_OCR_DPI, int(_OCR_MAX_SIDE / longest)) if longest else _OCR_DPI
    pix = page.get_pixmap(dpi=dpi, alpha=False)
    return Image.frombytes("RGB", (pix.width, pix.height), pix.samples)


def _rows_from_ocr(
    document: Any, semester: str, tz: str
) -> tuple[list[TimetableRow], list[str]] | None:
    """The picture reader; None when this Dell has no Tesseract to read with."""
    try:
        import pytesseract

        pytesseract.get_tesseract_version()
    except Exception:
        return None
    rows: list[TimetableRow] = []
    unparsed: list[str] = []
    for page in document:
        page_rows, page_unparsed = _rows_from_picture(
            _phrases(_ocr_words(_render(page))), semester, tz
        )
        rows.extend(page_rows)
        unparsed.extend(page_unparsed)
    return rows, unparsed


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
    if rows:
        return ParsedTimetable(_dedupe(rows), unparsed, reader="lines")
    # No text found anything: the timetable may be a picture (2026-11-05, a
    # screenshot saved as PDF imported as "No classes found").
    if sum(len(text.strip()) for text in text_pages) < 40:
        document = pymupdf.open(stream=data, filetype="pdf")
        try:
            pictured = _rows_from_ocr(document, semester, tz)
        finally:
            document.close()
        if pictured is None:
            return ParsedTimetable(
                [], ["This PDF is a picture and this Dell has no OCR installed."], reader="none"
            )
        rows, unparsed = pictured
        if rows:
            return ParsedTimetable(_dedupe(rows), unparsed, reader="ocr")
    return ParsedTimetable([], unparsed, reader="none")
