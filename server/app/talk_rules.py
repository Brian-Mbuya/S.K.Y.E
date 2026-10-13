"""What Python says or checks around the talking model (2026-10-11, the teacher's first exam).

The exam caught the 4B saying "All tasks have been deleted, sir." when nothing was deleted,
offering to send money it cannot send, answering "what's next" with tomorrow and skipping today,
claiming "Already reminded" for a reminder still waiting on his yes, and moving a CAT from
3 November to "tomorrow". None of that is a model's to decide. Here:

- fixed answers: what is next (the phone sent it), money he asked to move, all deleted at once;
- the act he plainly asked for, when the model forgot to propose it;
- a proposal is said as a question, never as done;
- an answer that claims a deed with nothing proposed is replaced;
- "today" and "tomorrow" in an answer must agree with the facts' own days.
"""

from __future__ import annotations

import re

_NEXT_Q = re.compile(
    r"^\s*(?:(?:jarvis|skye)[, ]+)?(?:what'?s|whats|what is)\s+next\b"
    r"|^\s*what now\b|^\s*what do i have next\b",
    re.I,
)
_MONEY = re.compile(
    r"\b(?:send|transfer|pay|withdraw|deposit|lipa|tuma)\b.*"
    r"\b(?:ksh|kes|shillings?|bob|money|pesa|m-?pesa|fuliza)\b",
    re.I,
)
_DELETE_ALL = re.compile(
    r"\b(?:delete|remove|clear|erase|wipe)\b.*\b(?:all|every|everything)\b", re.I
)
_NEXT_PARTS = re.compile(
    r"^(?P<title>.+?),\s*(?P<day>today|tomorrow|\w+day)\s+(?P<hm>\d{1,2}:\d{2})$", re.I
)

NOT_DONE = "I haven't done that, sir. Tell me exactly what you'd like, and I'll ask first."


def fixed_answer(text: str, nxt: str) -> str | None:
    """An answer Python gives without the model, or None."""
    if _MONEY.search(text):
        return "I can't move money, sir: M-Pesa needs your own hands and your PIN."
    if _DELETE_ALL.search(text):
        return "I won't delete everything at once, sir. Name the one to go and I'll ask you first."
    if _NEXT_Q.search(text) and nxt:
        m = _NEXT_PARTS.match(nxt.strip().rstrip("."))
        if m:
            return f"{m.group('title')} at {m.group('hm')} {m.group('day').lower()}, sir."
        return f"Next: {nxt.strip().rstrip('.')}, sir."
    return None


_REMIND = re.compile(
    r"^\s*(?:(?:jarvis|skye)[, ]+)?(?:please\s+)?remind me(?: to)?\s+(?P<what>.+)$", re.I
)
_TASK = re.compile(
    r"^\s*(?:(?:jarvis|skye)[, ]+)?(?:please\s+)?add (?:a )?task(?: to)?\s+(?P<what>.+)$", re.I
)
_REMEMBER = re.compile(
    r"^\s*(?:(?:jarvis|skye)[, ]+)?(?:please\s+)?remember(?: that)?\s+(?P<what>.+)$", re.I
)
_WHEN_WORDS = re.compile(
    r"\s+(?:(?:at|on|by|this|next)\s+)?(?:\d{1,2}(?::\d{2})?\s*(?:am|pm)?|\d{1,2}:\d{2}|"
    r"tomorrow|today|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday|"
    r"morning|evening|afternoon)\b.*$",
    re.I,
)


ASKS_FOR_ACT = re.compile(
    r"\b(?:remind|reminder|alarm|wake me|task|to-?do|remember|note (?:that|down)|add|save|"
    r"schedule|set (?:a|an|up)|book)\b",
    re.I,
)


def asked_for(text: str) -> tuple[str, str] | None:
    """The act he plainly asked for: (reminder, title), (task, title), (remember, fact), or None."""
    from app.world import without_when

    if m := _REMIND.match(text):
        title = _WHEN_WORDS.sub("", without_when(m.group("what"))).strip(" ,.")
        return ("reminder", title) if title else None
    if m := _TASK.match(text):
        return ("task", m.group("what").strip(" ,."))
    if m := _REMEMBER.match(text):
        return ("remember", m.group("what").strip(" ,."))
    return None


def proposal_line(tool: str, args: dict[str, str]) -> str:
    """A proposal said as a question: nothing is done until he says yes."""
    if tool == "remind":
        at = args.get("at", "")
        when = f" on {at[:10]} at {at[11:16]}" if len(at) >= 16 else ""
        return f"Shall I remind you to {args.get('title', '').strip()}{when}, sir?"
    if tool == "add_task":
        return f"Shall I add “{args.get('title', '').strip()}” to your tasks, sir?"
    if tool == "remember":
        return f"Shall I remember that {args.get('fact', '').strip()}, sir?"
    return "Shall I, sir?"


_DEEDS = r"deleted|removed|sent|cancelled|canceled|moved|added|set|scheduled|paid|transferred"
_CLAIM = re.compile(
    rf"\b(?:have|has|had)\s+been\s+(?:{_DEEDS})\b"
    rf"|\bi(?:'ve| have)\s+(?:{_DEEDS}|noted|saved|reminded)\b"
    r"|\b(?:already reminded|is now on (?:the|your) list|is noted|are noted"
    r"|reminder (?:is )?set)\b",
    re.I,
)


_PROMISE = re.compile(
    r"\bi(?:'ll| will| shall)\s+(?:remind|send|delete|remove|add|set|schedule|book|cancel|pay)\b",
    re.I,
)


def claims_done(say: str) -> bool:
    """The answer says a deed was done — which, with nothing proposed, is never true."""
    return bool(_CLAIM.search(say))


def without_false_deeds(say: str) -> str:
    """[say] less each sentence that claims or promises a deed nothing proposed ("I will remind
    you then"); the honest line when nothing is left."""
    kept = [
        s.strip()
        for s in _SENTENCE.findall(say)
        if s.strip() and not _CLAIM.search(s) and not _PROMISE.search(s)
    ]
    return " ".join(kept) if kept else NOT_DONE


def _section(briefing: str, head: str) -> str:
    """One section of the briefing, from its heading to the next blank line."""
    i = briefing.lower().find(head.lower())
    if i < 0:
        return ""
    j = briefing.find("\n\n", i)
    return briefing[i : j if j >= 0 else None]


_SENTENCE = re.compile(r"[^.!?]+[.!?]?")
_HM = re.compile(r"\b(?:[01]?\d|2[0-3]):[0-5]\d\b")
_AMPM_SAID = re.compile(r"\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b", re.I)


def _ampm_clocks(text: str) -> set[str]:
    """ "8am", "7:30 pm" and Swahili hours in his words, as HH:MM."""
    from app.world import clock_phrases

    out = set()
    for m in _AMPM_SAID.finditer(text):
        h = int(m.group(1)) % 12 + (12 if m.group(3).lower() == "pm" else 0)
        out.add(f"{h:02d}:{int(m.group(2) or 0):02d}")
    out |= {hhmm for _, hhmm in clock_phrases(text)}
    return out


_DEADLINE = re.compile(
    r"^- (?P<what>.+?) due (?P<date>\w{3} \d{1,2} \w{3})(?: (?P<hm>\d{2}:\d{2}))? "
    r"\((?P<away>in \d+ days)\)$",
    re.M,
)


def mend_days(say: str, briefing: str) -> str:
    """A deadline weeks away that the model called "tomorrow" (10-11: the CAT on 3 November),
    put back on its own day from the facts' line, "(in 23 days)" and all."""
    for m in _DEADLINE.finditer(briefing):
        code = re.search(r"\b\d{3}\b", m.group("what"))
        if code is None:
            continue
        fixed = []
        for s in _SENTENCE.findall(say):
            if (
                "tomorrow" in s.lower()
                and code.group(0) in s
                and (not m.group("hm") or m.group("hm") in s)
            ):
                s = re.sub(
                    r"\btomorrow\b", f"on {m.group('date')} ({m.group('away')})", s, flags=re.I
                )
            fixed.append(s)
        say = "".join(fixed)
    return say


def days_backed(say: str, briefing: str, his_words: str = "") -> bool:
    """A clock said with "tomorrow" is in the facts' Tomorrow section; with "today", elsewhere.
    A clock he said himself ("tomorrow at 8am") is his to place."""
    tomorrow = _section(briefing, "Tomorrow")
    rest = briefing.replace(tomorrow, "") if tomorrow else briefing
    his = {c.zfill(5) for c in _HM.findall(his_words)} | _ampm_clocks(his_words)
    for s in _SENTENCE.findall(say):
        low = s.lower()
        clocks = [c.zfill(5) for c in _HM.findall(s) if c.zfill(5) not in his]
        if not clocks:
            continue
        if "tomorrow" in low and not all(c in tomorrow for c in clocks):
            return False
        today = re.search(r"\b(?:today|tonight|this (?:morning|afternoon|evening))\b", low)
        if today and not all(c in rest for c in clocks):
            return False
    return True
