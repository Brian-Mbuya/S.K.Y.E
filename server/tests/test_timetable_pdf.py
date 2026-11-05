"""The timetable PDF, read without a model.

The university's "SCHEDULED TIMETABLE REPORT" is a ruled grid. These tests
draw one with PyMuPDF — the same shape, days down the side and the four
teaching slots across the top — and check the reader places every class,
carries a merged day cell forward, survives a re-import, and falls back to
reading lines when there is no grid at all.
"""

import shutil
from collections.abc import AsyncIterator, Iterator
from datetime import time
from pathlib import Path

import pymupdf
import pytest
from fastapi.testclient import TestClient
from sqlalchemy.ext.asyncio import AsyncSession, async_sessionmaker, create_async_engine
from sqlalchemy.pool import StaticPool

from app.academics.timetable_pdf import (
    parse_cell,
    parse_slot_label,
    parse_time_range,
    parse_timetable_pdf,
)
from app.auth.jwt import mint_token
from app.config import get_settings
from app.db import Base, get_session
from app.main import app

SLOTS = ("07:00-10:00", "10:00-13:00", "13:00-16:00", "16:00-19:00")
# (day label, [cell per slot]) — the Year 4 week from the report.
WEEK = [
    ("MONDAY", ["", "", "COSC 434\nSRP R403\nDr. Kim", ""]),
    ("TUESDAY", ["COSC 472\nBSR401", "", "", ""]),
    ("WEDNESDAY", ["", "COSC 428\nSRP B01C", "COSC 435\nBSL303", "COSC 464\nSRP B01A"]),
    ("THURSDAY", ["", "", "", ""]),
    ("FRIDAY", ["COSC 451\nBSL303", "", "", ""]),
]


def _grid_pdf(week: list[tuple[str, list[str]]] = WEEK, *, title: bool = True) -> bytes:
    """A ruled timetable grid, as the university prints it."""
    document = pymupdf.open()
    page = document.new_page(width=842, height=595)  # landscape A4
    if title:
        page.insert_text((40, 40), "CHUKA UNIVERSITY - SCHEDULED TIMETABLE REPORT", fontsize=12)
        page.insert_text((40, 58), "BSc Computer Science Year 4 - Semester 1", fontsize=10)
    left, top = 40.0, 80.0
    day_width, slot_width, row_height = 110.0, 170.0, 80.0
    columns = [left, left + day_width] + [
        left + day_width + slot_width * (i + 1) for i in range(len(SLOTS))
    ]
    rows = [top + row_height * i for i in range(len(week) + 2)]
    for x in columns:
        page.draw_line((x, rows[0]), (x, rows[-1]))
    for y in rows:
        page.draw_line((columns[0], y), (columns[-1], y))
    page.insert_text((columns[0] + 6, rows[0] + 20), "DAY / TIME", fontsize=9)
    for index, slot in enumerate(SLOTS):
        page.insert_text((columns[index + 1] + 6, rows[0] + 20), slot, fontsize=9)
    for row_index, (day, cells) in enumerate(week):
        y = rows[row_index + 1]
        page.insert_text((columns[0] + 6, y + 20), day, fontsize=9)
        for slot_index, cell in enumerate(cells):
            if not cell:
                continue
            for line_index, line in enumerate(cell.split("\n")):
                page.insert_text(
                    (columns[slot_index + 1] + 6, y + 20 + 13 * line_index), line, fontsize=9
                )
    data = document.tobytes()
    document.close()
    return data


def _lines_pdf() -> bytes:
    document = pymupdf.open()
    page = document.new_page()
    lines = [
        "TIMETABLE",
        "Monday",
        "13:00 - 16:00",
        "COSC 434",
        "SRP R403",
        "Tuesday",
        "07:00 - 10:00 COSC 472 BSR401",
    ]
    for index, line in enumerate(lines):
        page.insert_text((40, 60 + 16 * index), line, fontsize=10)
    data = document.tobytes()
    document.close()
    return data


def test_time_ranges_in_every_print_style() -> None:
    assert parse_time_range("07:00-10:00") == (time(7, 0), time(10, 0))
    assert parse_time_range("7.00 – 10.00") == (time(7, 0), time(10, 0))
    assert parse_time_range("1600-1900") == (time(16, 0), time(19, 0))
    assert parse_time_range("7:00 AM to 10:00 AM") == (time(7, 0), time(10, 0))
    assert parse_time_range("1:00 PM - 4:00 PM") == (time(13, 0), time(16, 0))
    assert parse_time_range("MONDAY") is None
    assert parse_time_range("10:00-07:00") is None  # ends before it starts


def test_a_cell_yields_code_venue_and_lecturer() -> None:
    assert parse_cell("COSC 434\nSRP R403\nDr. Kim") == [("COSC 434", "SRP R403", "Dr. Kim")]
    # The real report prints the lecturer above the room, and folds the page
    # footer into the last cell of a block. Shape decides, not order.
    assert parse_cell("COSC 472\nKelvin Gogo Otieno\nBSR401") == [
        ("COSC 472", "BSR401", "Kelvin Gogo Otieno")
    ]
    assert parse_cell("COSC 472\nKelvin Gogo Otieno\nPage 2") == [
        ("COSC 472", "", "Kelvin Gogo Otieno")
    ]
    assert parse_cell("COSC 451\nEdna Chebet Too\nBSL303\nTotal scheduled entries: 6") == [
        ("COSC 451", "BSL303", "Edna Chebet Too")
    ]
    assert parse_cell("COSC 435\nSaif Kinyori\nSRP B01A") == [
        ("COSC 435", "SRP B01A", "Saif Kinyori")
    ]
    assert parse_cell("COSC472 BSR401") == [("COSC 472", "BSR401", "")]
    assert parse_cell("COSC 434\nSRP R403\nCOSC 435\nBSL303") == [
        ("COSC 434", "SRP R403", ""),
        ("COSC 435", "BSL303", ""),
    ]
    assert parse_cell("Lunch") == []


def test_the_grid_is_read_by_geometry() -> None:
    parsed = parse_timetable_pdf(_grid_pdf(), semester="2026.1")
    assert parsed.reader == "grid"
    got = {
        (row.weekday, row.start_time, row.end_time, row.course_code, row.venue, row.lecturer)
        for row in parsed.rows
    }
    assert got == {
        (0, time(13, 0), time(16, 0), "COSC 434", "SRP R403", "Dr. Kim"),
        (1, time(7, 0), time(10, 0), "COSC 472", "BSR401", ""),
        (2, time(10, 0), time(13, 0), "COSC 428", "SRP B01C", ""),
        (2, time(13, 0), time(16, 0), "COSC 435", "BSL303", ""),
        (2, time(16, 0), time(19, 0), "COSC 464", "SRP B01A", ""),
        (4, time(7, 0), time(10, 0), "COSC 451", "BSL303", ""),
    }
    assert all(row.semester == "2026.1" for row in parsed.rows)
    assert parsed.unparsed == []


def test_a_day_spanning_two_rows_is_carried_forward() -> None:
    # Two groups on Wednesday print as two rows under one merged day cell.
    week = [
        ("MONDAY", ["", "", "COSC 434\nSRP R403", ""]),
        ("WEDNESDAY", ["", "COSC 428\nSRP B01C", "", ""]),
        ("", ["", "", "COSC 435\nBSL303", ""]),
    ]
    parsed = parse_timetable_pdf(_grid_pdf(week))
    assert {(row.weekday, row.course_code) for row in parsed.rows} == {
        (0, "COSC 434"),
        (2, "COSC 428"),
        (2, "COSC 435"),
    }


def test_lines_are_read_when_there_is_no_grid() -> None:
    parsed = parse_timetable_pdf(_lines_pdf())
    assert parsed.reader == "lines"
    assert {(row.weekday, row.start_time, row.course_code, row.venue) for row in parsed.rows} == {
        (0, time(13, 0), "COSC 434", "SRP R403"),
        (1, time(7, 0), "COSC 472", "BSR401"),
    }


def test_not_a_timetable_reads_nothing() -> None:
    document = pymupdf.open()
    document.new_page().insert_text((40, 60), "Distributed Systems, lecture 3 notes", fontsize=10)
    data = document.tobytes()
    document.close()
    parsed = parse_timetable_pdf(data)
    assert parsed.rows == []
    assert parsed.reader == "none"


# --- the endpoint -----------------------------------------------------------


@pytest.fixture
def client() -> Iterator[TestClient]:
    engine = create_async_engine(
        "sqlite+aiosqlite:///:memory:",
        poolclass=StaticPool,
        connect_args={"check_same_thread": False},
    )

    async def _session() -> AsyncIterator[AsyncSession]:
        async with engine.begin() as connection:
            await connection.run_sync(Base.metadata.create_all)
        async with async_sessionmaker(engine, expire_on_commit=False)() as session:
            yield session

    previous = app.dependency_overrides.get(get_session)
    app.dependency_overrides[get_session] = _session
    try:
        yield TestClient(app)
    finally:
        if previous is not None:
            app.dependency_overrides[get_session] = previous
        else:
            del app.dependency_overrides[get_session]


@pytest.fixture
def headers() -> dict[str, str]:
    return {"Authorization": f"Bearer {mint_token(get_settings(), subject='brian')}"}


def _upload(client: TestClient, headers: dict[str, str], data: bytes) -> dict:
    response = client.post(
        "/academics/timetable/import-pdf",
        headers=headers,
        files={"file": ("timetable.pdf", data, "application/pdf")},
    )
    assert response.status_code == 200, response.text
    return response.json()


def test_import_creates_missing_units_and_is_idempotent(
    client: TestClient, headers: dict[str, str]
) -> None:
    assert (
        client.post(
            "/academics/semesters",
            headers=headers,
            json={"label": "2026.1", "starts_on": "2026-09-01", "ends_on": "2026-12-12"},
        ).status_code
        == 201
    )
    # One unit typed in already, under the current semester: it must be reused.
    assert (
        client.post(
            "/academics/courses",
            headers=headers,
            json={"code": "COSC 434", "title": "Distributed Systems"},
        ).status_code
        == 201
    )

    first = _upload(client, headers, _grid_pdf())
    assert first["imported"] == 6
    assert first["already_there"] == 0
    assert first["reader"] == "grid"
    assert sorted(first["units_created"]) == [
        "COSC 428",
        "COSC 435",
        "COSC 451",
        "COSC 464",
        "COSC 472",
    ]
    monday = [slot for slot in first["slots"] if slot["weekday"] == 0]
    assert monday[0]["course_code"] == "COSC 434"
    assert monday[0]["course_title"] == "Distributed Systems"
    assert monday[0]["venue"] == "SRP R403"

    courses = client.get("/academics/courses", headers=headers).json()
    assert len([c for c in courses if c["code"] == "COSC 434"]) == 1
    assert all(c["semester"] == "2026.1" for c in courses)

    again = _upload(client, headers, _grid_pdf())
    assert again["imported"] == 0
    assert again["already_there"] == 6
    assert client.get("/academics/timetable", headers=headers).json().__len__() == 6


def test_import_without_a_semester_still_lands(client: TestClient, headers: dict[str, str]) -> None:
    result = _upload(client, headers, _grid_pdf())
    assert result["imported"] == 6
    assert all(
        c["semester"] == "Unspecified"
        for c in client.get("/academics/courses", headers=headers).json()
    )


def test_a_non_pdf_is_refused(client: TestClient, headers: dict[str, str]) -> None:
    response = client.post(
        "/academics/timetable/import-pdf",
        headers=headers,
        files={"file": ("notes.txt", b"not a pdf", "text/plain")},
    )
    assert response.status_code == 422


# --- the real report's shape (v5 phase 5) -------------------------------------


def _sectioned_pdf(week: list[tuple[str, list[str]]] = WEEK) -> bytes:
    """The day as a section header above each table block, no day column.

    This is how the Chuka report actually prints: "MONDAY" as a line of text,
    then a ruled block whose header row is the four teaching slots and whose
    single row holds the classes. Every class once imported as 16:00–19:00
    because the grid reader found no day in any column and the line reader
    then carried one time range across the whole page.
    """
    document = pymupdf.open()
    page = document.new_page(width=842, height=595)
    page.insert_text((40, 40), "CHUKA UNIVERSITY - SCHEDULED TIMETABLE REPORT", fontsize=12)
    left, slot_width, row_height = 40.0, 190.0, 56.0
    columns = [left + slot_width * i for i in range(len(SLOTS) + 1)]
    y = 70.0
    for day, cells in week:
        if not any(cells):
            continue
        page.insert_text((left, y), day, fontsize=10)
        top = y + 8
        rows = [top, top + 22, top + 22 + row_height]
        for x in columns:
            page.draw_line((x, rows[0]), (x, rows[-1]))
        for ry in rows:
            page.draw_line((columns[0], ry), (columns[-1], ry))
        for index, slot in enumerate(SLOTS):
            page.insert_text((columns[index] + 6, rows[0] + 15), slot, fontsize=9)
        for slot_index, cell in enumerate(cells):
            for line_index, line in enumerate(cell.split("\n")):
                if line:
                    page.insert_text(
                        (columns[slot_index] + 6, rows[1] + 14 + 12 * line_index),
                        line,
                        fontsize=8,
                    )
        y = rows[-1] + 30
    data = document.tobytes()
    document.close()
    return data


def test_a_day_printed_above_the_block_names_the_whole_block() -> None:
    week = [
        ("MONDAY", ["", "", "COSC 434\nSRP R403\nDr. Kim", ""]),
        ("TUESDAY", ["COSC 472\nBSR401\nMr. Otieno", "", "", ""]),
        ("WEDNESDAY", ["", "COSC 428\nSRP B01C", "COSC 435\nBSL303", "COSC 464\nSRP B01A"]),
        ("FRIDAY", ["COSC 451\nBSL303", "", "", ""]),
    ]
    parsed = parse_timetable_pdf(_sectioned_pdf(week), semester="2026.1")
    assert parsed.reader == "grid"
    got = {
        (row.weekday, row.start_time, row.end_time, row.course_code, row.venue, row.lecturer)
        for row in parsed.rows
    }
    assert got == {
        (0, time(13, 0), time(16, 0), "COSC 434", "SRP R403", "Dr. Kim"),
        (1, time(7, 0), time(10, 0), "COSC 472", "BSR401", "Mr. Otieno"),
        (2, time(10, 0), time(13, 0), "COSC 428", "SRP B01C", ""),
        (2, time(13, 0), time(16, 0), "COSC 435", "BSL303", ""),
        (2, time(16, 0), time(19, 0), "COSC 464", "SRP B01A", ""),
        (4, time(7, 0), time(10, 0), "COSC 451", "BSL303", ""),
    }
    assert parsed.unparsed == []


def test_a_block_with_no_day_anywhere_is_reported_not_guessed() -> None:
    document = pymupdf.open()
    page = document.new_page(width=842, height=595)
    left, slot_width = 40.0, 190.0
    columns = [left + slot_width * i for i in range(len(SLOTS) + 1)]
    rows = [80.0, 102.0, 160.0]
    for x in columns:
        page.draw_line((x, rows[0]), (x, rows[-1]))
    for ry in rows:
        page.draw_line((columns[0], ry), (columns[-1], ry))
    for index, slot in enumerate(SLOTS):
        page.insert_text((columns[index] + 6, rows[0] + 15), slot, fontsize=9)
    page.insert_text((columns[2] + 6, rows[1] + 14), "COSC 434", fontsize=8)
    data = document.tobytes()
    document.close()
    parsed = parse_timetable_pdf(data)
    assert parsed.rows == []
    assert any("COSC 434" in item for item in parsed.unparsed)


def test_the_line_reader_never_inherits_a_stale_slot() -> None:
    document = pymupdf.open()
    page = document.new_page()
    lines = [
        "Monday",
        "16:00 - 19:00",
        "COSC 464",
        "SRP B01A",
        "Wednesday",
        "COSC 428",  # no time of its own: must not become a 16:00 class
        "SRP B01C",
        "Friday",
        "07:00 - 10:00 COSC 451 BSL303",
    ]
    for index, line in enumerate(lines):
        page.insert_text((40, 60 + 16 * index), line, fontsize=10)
    data = document.tobytes()
    document.close()
    parsed = parse_timetable_pdf(data)
    assert parsed.reader == "lines"
    assert {(row.weekday, row.start_time, row.course_code) for row in parsed.rows} == {
        (0, time(16, 0), "COSC 464"),
        (4, time(7, 0), "COSC 451"),
    }
    assert any("COSC 428" in item for item in parsed.unparsed)


# --- the real thing ----------------------------------------------------------------


REAL_PDF = Path(__file__).parent / "fixtures" / "chuka_timetable_2026s1.pdf"


def test_the_real_chuka_report_reads_exactly() -> None:
    """The Directorate's own PDF (31 Aug 2026), as Brian dropped it in.

    Two pages, a day name above each ruled block, the venue in the first
    column and "CODE / Lecturer" in the cell. Six classes, every venue a
    room, every lecturer a name, nothing unparsed.
    """
    parsed = parse_timetable_pdf(REAL_PDF.read_bytes(), semester="2026.1")
    assert parsed.reader == "grid"
    got = sorted(
        (row.weekday, row.start_time, row.end_time, row.course_code, row.venue, row.lecturer)
        for row in parsed.rows
    )
    assert got == [
        (0, time(13, 0), time(16, 0), "COSC 434", "SRP R403", "Anthony Mbugua Ngereki"),
        (1, time(7, 0), time(10, 0), "COSC 472", "BSR401", "Kelvin Gogo Otieno"),
        (2, time(10, 0), time(13, 0), "COSC 428", "SRP B01C", "Bernard Ong'Era Osero"),
        (2, time(13, 0), time(16, 0), "COSC 435", "BSL303", "Saif Kinyori"),
        (2, time(16, 0), time(19, 0), "COSC 464", "SRP B01A", "David Gitonga Mwathi"),
        (4, time(7, 0), time(10, 0), "COSC 451", "BSL303", "Edna Chebet Too"),
    ]
    assert parsed.unparsed == []


# --- a timetable that is a picture (2026-11-05) -------------------------------------

PICTURE_PDF = Path(__file__).parent / "fixtures" / "chuka_timetable_2026-11_picture.pdf"
NEEDS_OCR = pytest.mark.skipif(shutil.which("tesseract") is None, reason="needs Tesseract")


def test_bare_hour_headers_are_teaching_slots() -> None:
    assert parse_slot_label("7 To 10") == (time(7, 0), time(10, 0))
    assert parse_slot_label("10 To 1") == (time(10, 0), time(13, 0))
    assert parse_slot_label("1 To 4") == (time(13, 0), time(16, 0))
    assert parse_slot_label("4To7") == (time(16, 0), time(19, 0))
    assert parse_slot_label("07:00-10:00") == (time(7, 0), time(10, 0))
    # A date is not a slot, and bare hours never match inside running text.
    assert parse_slot_label("Meet on 11-03 at the library") is None
    assert parse_slot_label("COSC 434") is None


def test_a_bare_hour_header_grid_is_read() -> None:
    """The same grid with "7 To 10" headers instead of "07:00-10:00"."""
    document = pymupdf.open()
    page = document.new_page(width=842, height=595)
    labels = ("DAY", "7 To 10", "10 To 1", "1 To 4", "4 To 7")
    left, top, column, row = 40.0, 60.0, 150.0, 60.0
    grid = [labels, ("MONDAY", "", "COSC 435\nS303", "COSC 434\nSRPR 403", "")]
    for r, cells in enumerate(grid):
        for c, text in enumerate(cells):
            rect = pymupdf.Rect(
                left + c * column, top + r * row, left + (c + 1) * column, top + (r + 1) * row
            )
            page.draw_rect(rect, color=(0, 0, 0), width=0.8)
            if text:
                page.insert_textbox(rect + (4, 4, -4, -4), text, fontsize=9)
    data = document.tobytes()
    document.close()
    parsed = parse_timetable_pdf(data)
    assert sorted((r.weekday, r.start_time, r.course_code) for r in parsed.rows) == [
        (0, time(10, 0), "COSC 435"),
        (0, time(13, 0), "COSC 434"),
    ]


@NEEDS_OCR
def test_a_pictured_timetable_is_read_by_ocr() -> None:
    """Brian's timetable as a picture inside a PDF: no text, so it once imported
    as "No classes found". Every class lands on its day and slot, a room that
    prints like a unit ("SRPR 403") stays the venue, and OCR's "$303"/"BO1A"
    come back as S303/B01A."""
    parsed = parse_timetable_pdf(PICTURE_PDF.read_bytes(), semester="2026.1")
    assert parsed.reader == "ocr"
    got = sorted(
        (row.weekday, row.start_time, row.end_time, row.course_code, row.venue)
        for row in parsed.rows
    )
    assert got == [
        (0, time(10, 0), time(13, 0), "COSC 435", "S303 (S207)"),
        (0, time(13, 0), time(16, 0), "COSC 434", "SRPR 403"),
        (1, time(7, 0), time(10, 0), "COSC 451", "Lab 4"),
        (2, time(7, 0), time(10, 0), "COSC 428", "S306"),
        (2, time(16, 0), time(19, 0), "COSC 464", "SRP B01A"),
        (4, time(10, 0), time(13, 0), "COSC 472", "SGT1"),
    ]
    assert parsed.unparsed == []


def test_a_revised_timetable_replaces_the_old_slots(
    client: TestClient, headers: dict[str, str]
) -> None:
    """Re-importing a changed timetable moves a unit; it never keeps both."""
    _upload(client, headers, _grid_pdf())
    moved = [
        ("MONDAY", ["", "", "COSC 434\nSRP R403", ""]),
        ("TUESDAY", ["", "", "", ""]),
        ("WEDNESDAY", ["", "COSC 428\nSRP B01C", "COSC 435\nBSL303", "COSC 464\nSRP B01A"]),
        ("THURSDAY", ["", "", "", ""]),
        ("FRIDAY", ["COSC 451\nBSL303", "COSC 472\nSGT1", "", ""]),
    ]
    result = _upload(client, headers, _grid_pdf(moved))
    assert result["imported"] == 1
    assert result["retired"] == 1
    slots = client.get("/academics/timetable", headers=headers).json()
    cosc472 = [(s["weekday"], s["start_time"][:5]) for s in slots if s["course_code"] == "COSC 472"]
    assert cosc472 == [(4, "10:00")]
    assert len(slots) == 6
