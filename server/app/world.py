"""What Jarvis knows about the world Brian lives in, written down once for every model and rule.

2026-10-11, Brian: "make sure to enhance the model so they know what real world stuff is, like
church and campus and so on". Two kinds of knowing live here:

- PRIMER: plain sentences a model reads before it answers or reads a message — Chuka, the
  semester, church, money, matatus, the Swahili he writes in.
- Swahili time, read by Python (a model gets it wrong): the day's hours are counted from 06:00,
  so "saa nane" is 14:00, "saa mbili asubuhi" 08:00, "saa moja usiku" 19:00. The same cases are
  pinned for the phone's reader in `shared/world/swahili_time.jsonl`.
"""

from __future__ import annotations

import re
from datetime import date, timedelta

PRIMER = """\
What you know about his world (common sense, not his data):
- Chuka University is in Chuka town, Tharaka-Nithi County, Kenya. Time is East Africa Time \
(UTC+3). A unit has a code such as COSC 434; a semester has CATs (continuous assessment \
tests, about 30% of the grade) in the middle and final exams (about 70%) at the end; a \
"supp" is a resit and a "practical" is a lab session.
- Campus holds the lecture halls, labs, the library and the cafeteria. A lecture hall or \
the library means quiet: the phone stays silent there. He revises at the library.
- A church is where he worships: his Sunday service runs about 10:00-13:00; fellowship, \
choir and CU (Christian Union) meetings are church things too. In a service the phone \
stays silent and nothing is asked of him; lunch usually follows.
- The gym is for a workout of about an hour; a high heart rate there is normal, not alarming.
- Money is Kenyan shillings (KSh) through M-Pesa. Fuliza is M-Pesa's overdraft and charges \
a fee every day it is owed. "Hotel" in Kenya usually means a cheap restaurant. Matatus \
(minibuses) leave from the stage; a fare in town is about KSh 50-100.
- Swahili and Sheng he uses: leo = today, kesho = tomorrow, keshokutwa = the day after, \
jana = yesterday, wiki ijayo = next week; asubuhi = morning, mchana = afternoon, jioni = \
evening, usiku = night. Swahili hours start at 06:00: saa moja = 07:00, saa nane = 14:00, \
saa moja usiku = 19:00. "Saa ngapi?" = what time?; "tukutane" = let's meet (so "tukutane saa \
ngapi kesho?" asks what time to meet tomorrow: answer with when he is free); "uko wapi?" = \
where are you?; "niko njiani" = I'm on my way; "sawa" = okay."""

_NUMBERS = {
    "moja": 1,
    "mbili": 2,
    "tatu": 3,
    "nne": 4,
    "tano": 5,
    "sita": 6,
    "saba": 7,
    "nane": 8,
    "tisa": 9,
    "kumi": 10,
}
_NUMBER = (
    r"kumi\s+na\s+(?:moja|mbili)|moja|mbili|tatu|nne|tano|sita|saba|nane|tisa|kumi|1[0-2]|[1-9]"
)
_SAA = re.compile(
    rf"(?<![a-z])saa\s+(?P<n>{_NUMBER})(?:[:.](?P<mm>[0-5]\d))?(?![\d:])"
    r"(?:\s*(?P<ampm>am|pm|a\.m\.|p\.m\.)(?![a-z]))?"
    r"(?P<part>\s+(?:na\s+nusu|na\s+robo|kasoro\s*robo|kasorobo))?"
    r"(?:\s+(?P<when>asubuhi|mchana|jioni|usiku|alfajiri))?",
    re.IGNORECASE,
)
# "kwa saa moja" (for an hour), "saa ngapi" (what time), "saa hii" (now): no clock.
_DURATION_BEFORE = re.compile(r"(?:\bkwa|\bmasaa|\bbaada\s+ya|\bndani\s+ya)\s*$", re.IGNORECASE)


def _swahili_number(raw: str) -> int | None:
    raw = " ".join(raw.lower().split())
    if raw.isdigit():
        return int(raw)
    if raw.startswith("kumi na "):
        rest = _NUMBERS.get(raw.removeprefix("kumi na "))
        return 10 + rest if rest else None
    return _NUMBERS.get(raw)


def _fits(hour24: int, when: str | None) -> bool:
    """Whether a 24h hour is the part of the day the word names."""
    match when:
        case "asubuhi":
            return 5 <= hour24 <= 11
        case "mchana":
            return 11 <= hour24 <= 16
        case "jioni":
            return 15 <= hour24 <= 19
        case "usiku":
            return hour24 >= 19 or hour24 <= 5
        case "alfajiri":
            return 3 <= hour24 <= 6
        case _:
            return True


def _swahili_to_24(n: int, when: str | None) -> int:
    """The Swahili hour [n] (1-12, counted from 06:00 or 18:00) as a 24h hour."""
    english = n + 6 if n <= 6 else n - 6  # 1..12 on the English clock face
    if when in ("usiku", "alfajiri"):
        # Night: saa moja..tano usiku = 19..23; saa sita usiku = midnight;
        # saa saba..kumi na mbili = 01..06.
        return (english + 12) % 24 if 7 <= english <= 11 else (0 if english == 12 else english)
    # Day: saa moja..tano = 07..11, saa sita = noon, saa saba..kumi na mbili = 13..18.
    return english if 7 <= english <= 12 else english + 12


def swahili_clock(text: str) -> str | None:
    """The first clock said the Swahili way ("saa nane", "saa 2 asubuhi"), as HH:MM, else None."""
    for m in _SAA.finditer(text):
        if _DURATION_BEFORE.search(text[: m.start()]):
            continue
        n = _swahili_number(m.group("n"))
        if n is None or not 1 <= n <= 12:
            continue
        minute = int(m.group("mm") or 0)
        when = (m.group("when") or "").lower() or None
        ampm = (m.group("ampm") or "").lower().replace(".", "")
        if ampm:
            # "saa 8pm": English hours.
            hour = n % 12 + (12 if ampm == "pm" else 0)
        else:
            hour = _swahili_to_24(n, when)
            if not _fits(hour, when) and n <= 12:
                # "saa 8 asubuhi": 14:00 is not morning; the English 8 am is meant.
                english = n % 12 + (12 if when in ("jioni", "usiku") and n < 12 else 0)
                if _fits(english, when):
                    hour = english
        part = " ".join((m.group("part") or "").lower().split())
        if part == "na nusu":
            minute += 30
        elif part == "na robo":
            minute += 15
        elif part in ("kasorobo", "kasoro robo"):
            minute -= 15
        total = (hour * 60 + minute) % (24 * 60)
        return f"{total // 60:02d}:{total % 60:02d}"
    return None


_DAY_WORDS = {
    "keshokutwa": "the day after tomorrow",
    "kesho": "tomorrow",
    "leo": "today",
    "jana": "yesterday",
}
_DAY_WORD = re.compile(r"\b(keshokutwa|kesho|leo|jana)\b", re.IGNORECASE)


def clock_phrases(text: str) -> list[tuple[str, str]]:
    """Each Swahili clock said in [text], as (the words, HH:MM)."""
    out = []
    for m in _SAA.finditer(text):
        if _DURATION_BEFORE.search(text[: m.start()]):
            continue
        hhmm = swahili_clock(m.group(0))
        if hhmm:
            out.append((m.group(0), hhmm))
    return out


def in_english(say: str) -> str:
    """[say] with Swahili days and clocks in English: "kesho saa nane" -> "tomorrow at 14:00"."""
    for words, hhmm in clock_phrases(say):
        say = re.sub(rf"(?:\bat\s+)?{re.escape(words)}", f"at {hhmm}", say, count=1)
    return _DAY_WORD.sub(lambda m: _DAY_WORDS[m.group(1).lower()], say)


def without_when(title: str) -> str:
    """A title without its Swahili day and clock: "call mum kesho saa nane" -> "call mum"."""
    for words, _ in clock_phrases(title):
        title = title.replace(words, " ")
    return " ".join(_DAY_WORD.sub(" ", title).split())


_SWAHILI_DAYS = {
    "jumatatu": 0,
    "jumanne": 1,
    "jumatano": 2,
    "alhamisi": 3,
    "ijumaa": 4,
    "jumamosi": 5,
    "jumapili": 6,
}


def swahili_day(text: str, today: date) -> date | None:
    """A day said in Swahili (keshokutwa, jana, juzi, Jumatano), from [today]; None otherwise."""
    low = text.lower()
    if re.search(r"\bkeshokutwa\b", low):
        return today + timedelta(days=2)
    if re.search(r"\bjana\b", low):
        return today - timedelta(days=1)
    if re.search(r"\bjuzi\b", low):
        return today - timedelta(days=2)
    for word, weekday in _SWAHILI_DAYS.items():
        if re.search(rf"\b{word}\b", low):
            return today + timedelta(days=(weekday - today.weekday()) % 7)
    return None
