# Timetable import: a pictured PDF read nothing (2026-11-05)

## What broke
Brian imported `class_timetable.pdf` from Settings and got "No classes found".
The file is a single picture (1536x662 PNG) inside a PDF: `pdftotext` and
PyMuPDF return zero characters. Both Dell readers (ruled grid, text lines) read
text only, so nothing could be found. Even with text, its headers ("7 To 10",
"10 To 1") have no minutes, which the time-range regex required.

## What changed (server only, no phone build)
- `timetable_pdf.py`
  - `parse_slot_label`: column headers with bare hours, read on the teaching day
    (1-6 is afternoon; an end not after the start is past noon). Anchored to the
    whole cell, so "11-03" in text is never a slot.
  - Third reader, `ocr`: only when the PDF has (almost) no text. Renders each page,
    runs Tesseract twice (plain, and light-on-dark for white header text on a dark
    band), joins words into phrases and places each unit code at its nearest day
    row and slot column. Venue is the phrase under the code. Fixes OCR misreads
    ("$303" -> S303, "BO1A" -> B01A, "7T010" -> 7 To 10). A room that prints like a
    unit ("SRPR 403" under "COSC 434") is the venue, not a second class.
  - `parse_cell`: same rule for text PDFs (two codes and nothing else = class + room).
- `setup_service.import_timetable_rows`: a revised timetable now REPLACES the old
  slots of every unit it names (soft delete via `delete_slot`, logged and undoable).
  Before, a re-import only added, so a moved class existed twice.
- `setup.py`: parse runs in a worker thread (OCR is ~3 s of CPU); response gains
  `retired` (old slots replaced). The phone ignores unknown keys.

## Tested
- Brian's PDF (fixture `tests/fixtures/chuka_timetable_2026-11_picture.pdf`): all 6
  class slots on the right day/time/venue, nothing unparsed, ~3 s.
  (Mon 435 10-13 S303 (S207); Mon 434 13-16 SRPR 403; Tue 451 7-10 Lab 4;
  Wed 428 7-10 S306; Wed 464 16-19 SRP B01A; Fri 472 10-13 SGT1.)
- New tests: bare-hour headers, bare-hour text grid, OCR fixture, revised import
  replaces. Full server suite 1122 passed; ruff + mypy clean on changed files.
- NOT yet tested: on the Dell (needs `docker compose up -d --build server`;
  tesseract is already in the image) and from the real phone.

## Open
- How imported slots coexist with WhatsApp-announced classes: today (since
  11-03) a slot only becomes a class on a day the class group announced it.
  Asked Brian whether the imported timetable should count as the default again.
- Phone picker accepts PDFs only; a screenshot (PNG/JPG) can't be picked yet.
