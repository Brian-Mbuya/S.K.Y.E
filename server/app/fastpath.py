"""Answering the questions that do not need a model.

"What time is my next class?" took twenty seconds. Not because the answer was
hard — it is one indexed row — but because every turn embedded the query over
the network, ran a hybrid search, then made **two** model round trips carrying
all fifty-eight tool schemas: one for the model to decide to call
``get_next_class``, another for it to read the result back out.

Three of those four costs buy nothing for a question whose answer is a lookup.

So a small router matches the shapes that are genuinely deterministic and calls
the tool directly. The model is not consulted at all, and the reply is formatted
from the tool's own output.

**Conservative on purpose.** A false positive here answers a question the user
did not ask, which is far worse than a slow correct answer — so anything with
extra clauses, conjunctions or qualifiers falls through to the full path. The
patterns are anchored and the message is length-capped: "what is my next class"
matches, "what is my next class and should I skip it to revise" does not.

**Still goes through the executor.** Non-negotiable 5 says every dispatch writes
an audit row and every tool declares a risk tier. A fast path that called tool
functions directly would quietly opt out of both, so this routes through
``execute_tool`` exactly like the model's own calls do.
"""

from __future__ import annotations

import re
from dataclasses import dataclass


# Only READ tools belong here. Anything that writes needs the model's reading of
# intent — "remind me at six" is not a lookup, and a router that guesses at a
# write is a router that eventually creates the wrong thing.
@dataclass(frozen=True)
class FastIntent:
    """One recognised question and the tool that answers it."""

    tool: str
    args: dict[str, object]
    # What to say when the tool returns nothing useful. Never a guess.
    empty: str


# Anchored, and deliberately narrow. Each pattern must match the *whole*
# message (after normalisation) so a question with a second clause falls
# through rather than being half-answered.
_ROUTES: tuple[tuple[re.Pattern[str], FastIntent], ...] = (
    (
        re.compile(r"^(what|when)('?s| is| are)? ?(my |the )?next class\??$"),
        FastIntent("get_next_class", {}, "You have no upcoming classes on your timetable."),
    ),
    (
        re.compile(
            r"^(what|which)('?s| is| are)? ?(my )?(classes|class) (today|do i have today)\??$"
        ),
        FastIntent("get_today_classes", {}, "You have no classes today."),
    ),
    (
        re.compile(r"^what time is it\??$|^what('?s| is) the time\??$"),
        FastIntent("get_current_time", {}, "I could not read the clock."),
    ),
    (
        re.compile(r"^what('?s| is| are)? ?(my )?(today'?s )?(study )?plan( for today)?\??$"),
        FastIntent("get_study_plan", {}, "No plan has been built for today yet."),
    ),
    (
        re.compile(r"^what (should i|do i) (study|revise)( (today|now|first))?\??$"),
        FastIntent("get_study_plan", {}, "No plan has been built for today yet."),
    ),
    (
        re.compile(
            r"^what('?s| is| are)? ?(my )?reminders?( do i have)?\??$|^list (my )?reminders\??$"
        ),
        FastIntent("list_reminders", {}, "You have no reminders set."),
    ),
    (
        re.compile(
            r"^what('?s| is| are)? ?(my )?(upcoming )?deadlines?\??$|^what('?s| is) due\??$"
        ),
        FastIntent("get_upcoming_deadlines", {}, "Nothing is due in the next week."),
    ),
    (
        re.compile(r"^what('?s| is| are)? ?(my )?tasks?\??$|^list (my )?tasks\??$"),
        FastIntent("list_tasks", {}, "You have no open tasks."),
    ),
    (
        re.compile(r"^where am i\??$"),
        FastIntent("get_current_context", {}, "The phone has not reported where you are."),
    ),
    (
        re.compile(
            r"^what (units|courses) (do i have|am i taking)\??$|^list (my )?(units|courses)\??$"
        ),
        FastIntent("list_units", {}, "No units are set up for this semester yet."),
    ),
    (
        # "have you read my COSC 473 papers", "did you read the cosc 451 exams".
        re.compile(
            r"^(have|did) you read (my |the )?[a-z]{2,5} ?\d{3}( past)?( papers?| exams?)?\??$"
        ),
        FastIntent("get_papers_read", {}, "No papers have been uploaded for that unit."),
    ),
)

# A question this long is not one of the shapes above, whatever it matches.
_MAX_LENGTH = 60


def normalise(message: str) -> str:
    """Lowercase, collapse whitespace, drop trailing punctuation."""
    return re.sub(r"\s+", " ", message.strip().lower()).rstrip(".!")


def match(message: str) -> FastIntent | None:
    """The intent this message is, or nothing.

    Returning ``None`` is the safe answer and the common one. This is a
    shortcut for a handful of shapes, not a classifier — if it starts guessing,
    it stops being a shortcut and becomes a second, worse model.
    """
    text = normalise(message)
    if not text or len(text) > _MAX_LENGTH:
        return None
    # A conjunction means a second request is hiding in there.
    if " and " in text or " then " in text:
        return None
    for pattern, intent in _ROUTES:
        if pattern.match(text):
            return intent
    return None
