"""Which messages matter, by rule (v5, 2026-09-20).

The phone forwards the notifications of the messaging apps — WhatsApp, SMS,
Telegram — as ``notifications`` events: the app, the sender or group, the
text. This module reads them and says which ones are worth a line on the
screen, and what one tap should type into the capture bar.

Rules, not a model, and deliberately: a class group saying "CAT on Friday
2pm, BSL303" is a deadline by its words, and the words are enough. Each
match adds a named point, the total is the score, and the reasons are kept so
"why did this one surface?" has an answer. A model could read the ambiguous
remainder later, as a background job on the P4; nothing here waits for one.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

# Notification packages this reads at all. Everything else on the
# `notifications` source is ignored here.
MESSAGING_PACKAGES = frozenset(
    {
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "com.google.android.apps.messaging",
        "com.android.mms",
        "com.samsung.android.messaging",
        "com.transsion.smsmms",
    }
)

IMPORTANT_AT = 3

_UNIT = re.compile(r"\b([A-Z]{4})\s?-?\s?(\d{3}[A-Z]?)\b")
_TIME = re.compile(r"\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)\b|\b([01]?\d|2[0-3]):([0-5]\d)\b", re.I)
_DATE = re.compile(
    r"\b(\d{1,2})(?:st|nd|rd|th)?\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\b"
    r"|\b(\d{1,2})[/.](\d{1,2})(?:[/.](\d{2,4}))?\b",
    re.I,
)
_DAY = re.compile(
    r"\b(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|"
    r"mon|tue|tues|wed|thur|thurs|fri|sat|sun|this week|next week)\b",
    re.I,
)
_DEADLINE = re.compile(
    r"\b(deadline|due|submit|submission|cat\b|cats\b|exam|exams|test|quiz|assignment|"
    r"presentation|defen[cs]e|project|report|lab report|hand in|handin)\b",
    re.I,
)
_SCHEDULE = re.compile(
    r"\b(class|classes|lecture|lectures|lab|tutorial|venue|room|hall|moved|cancelled|canceled|"
    r"postponed|rescheduled|shifted|starts at|meeting|attendance|register)\b",
    re.I,
)
_URGENT = re.compile(
    r"\b(urgent|asap|important|reminder|remember|please reply|kindly|mandatory|compulsory)\b", re.I
)
_QUESTION = re.compile(
    r"\?\s*$|\b(please reply|reply me|call me|get back to me|let me know|niambie|nijulishe)\b"
    r"|^(who|what|when|where|which|why|how|is there|are there|can you|could you|do you)\b",
    re.I,
)
_MONEY = re.compile(
    r"\b(ksh|kes|fees|fee|pay|payment|paid|balance|contribution|contribute)\b", re.I
)
_NOISE = re.compile(
    r"^(📷|🎥|🎤|📄|🎵|sticker|gif|voice message|photo|video|document|audio|missed voice call|"
    r"missed video call|\d+ new messages|checking for new messages|you were added|"
    r"joined using this group|changed the group|changed their phone number|"
    r"this message was deleted|\+?\d[\d ]{6,}$)",
    re.I,
)
_CLASS_GROUP = re.compile(
    r"\b(cosc|acmp|acsc|bsc|year\s?[1-5]|y[1-5]\b|class|unit|group|sem\b|semester|"
    r"comp sci|computer science)\b",
    re.I,
)
# Senders that are institutions, not people: their SMS is a ledger, never a
# chat to reply to. Matched by word so "Equity Bank" and "EQUITY" both count.
_NOT_PEOPLE = frozenset(
    {
        "MPESA",
        "M-PESA",
        "SAFARICOM",
        "FULIZA",
        "EQUITY",
        "KCB",
        "AIRTEL",
        "COOP",
        "NCBA",
        "ABSA",
        "HELB",
    }
)
_MONEY_MESSAGE = re.compile(
    r"m-pesa balance|fuliza m-pesa|transaction cost|confirmed\.?\s+payment of|available balance",
    re.I,
)
_KIND_WORDS = {
    "cat": "CAT",
    "cats": "CAT",
    "exam": "Exam",
    "exams": "Exam",
    "test": "Exam",
    "quiz": "Quiz",
    "assignment": "Assignment",
    "presentation": "Presentation",
    "project": "Project",
    "report": "Report",
    "lab report": "Report",
}


@dataclass
class Triage:
    score: int = 0
    reasons: list[str] = field(default_factory=list)
    sender: str = ""
    group: str | None = None
    unit: str | None = None
    kind: str | None = None
    when: str | None = None
    suggested_capture: str | None = None

    @property
    def important(self) -> bool:
        return self.score >= IMPORTANT_AT


def _institution(sender: str) -> bool:
    words = set(re.split(r"[^A-Z\-]+", sender.upper()))
    return bool(words & _NOT_PEOPLE)


def split_sender(title: str, text: str) -> tuple[str, str | None, str]:
    """WhatsApp puts the group in the title and "Sender: text" in the text."""
    title = title.strip()
    text = text.strip()
    match = re.match(r"^([^:\n]{1,60}):\s(.+)$", text, re.S)
    if match and title:
        who = match.group(1).strip()
        # "Bob: hello" under a title of "Bob" is a direct chat, not a group.
        if who.lower() == title.lower():
            return title, None, match.group(2).strip()
        return who, title, match.group(2).strip()
    # WhatsApp's own group title: "EB1/CS/23: Silvia", "Group (2 messages): ~ Mel".
    if ": " in title:
        group, who = title.split(": ", 1)
        group = re.sub(r"\s*\(\d+ messages?\)", "", group).strip()
        who = who.replace("~", "").replace("\u202f", " ").strip()
        if group and who and not who.lower().startswith("mentioned"):
            return who, group, text
        if group:
            return group, group, text
    return title, None, text


def triage(package: str, title: str, text: str, *, known_units: set[str] | None = None) -> Triage:
    """Score one message. Pure; the same message always scores the same."""
    result = Triage()
    if package not in MESSAGING_PACKAGES:
        return result
    sender, group, body = split_sender(title, text)
    result.sender, result.group = sender, group
    if not body or _NOISE.match(body):
        return result
    # Safaricom's money messages are the ledger's business, not a chat.
    if _institution(sender) or _MONEY_MESSAGE.search(body):
        return result

    unit = _UNIT.search(body.upper()) or _UNIT.search((group or "").upper())
    if unit:
        code = f"{unit.group(1)} {unit.group(2)}"
        if not known_units or code in known_units:
            result.unit = code
            result.score += 2
            result.reasons.append(f"names {code}")
    if group and _CLASS_GROUP.search(group):
        result.score += 2
        result.reasons.append(f"from {group}")

    deadline = _DEADLINE.search(body)
    if deadline:
        word = deadline.group(1).lower()
        result.kind = _KIND_WORDS.get(word, "Deadline")
        result.score += 3
        result.reasons.append(f"says {deadline.group(1).lower()}")
    if _SCHEDULE.search(body):
        result.score += 2
        result.reasons.append("about a class or venue")
    day = _DAY.search(body)
    date = _DATE.search(body)
    clock = _TIME.search(body)
    if day or date or clock:
        result.score += 2
        parts = [m.group(0) for m in (date, day, clock) if m]
        result.when = " ".join(parts)
        result.reasons.append(f"gives a time: {result.when}")
    if _URGENT.search(body):
        result.score += 1
        result.reasons.append("marked urgent")
    if _MONEY.search(body):
        result.score += 1
        result.reasons.append("about money")

    if result.important:
        pieces = [result.unit, result.kind, result.when]
        line = " ".join(p for p in pieces if p)
        if not line.strip() or (result.kind is None and result.unit is None):
            # No deadline shape. A question in a direct chat is his to answer; a
            # group line is not (2026-09-23: "4pm class iko" — Silvia confirming
            # his class in an admins-only group — became "Reply to EB1/CS/23").
            if group is None and _QUESTION.search(body):
                result.suggested_capture = f"Reply to {sender}: {body[:60]}".strip()
            return result
        result.suggested_capture = line
    return result
