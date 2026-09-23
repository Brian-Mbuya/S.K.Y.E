"""The privacy boundary, enforced in Python at the moment an event arrives.

The phone is the sensor computer and the server is the reasoning computer, and
the line between them is the point of this module. The device may send
``social_screen_minutes_30m = 22``. It may not send the coordinates, the
notification text, or the SMS body those numbers were derived from — and
"may not" has to mean a rejected request, not a policy document.

Two rules, both deliberately blunt:

**Deny by default.** A source with no consent row has no consent. Absence is
never permission, and a new sensor added to the app cannot start uploading
because someone forgot to write a rule for it.

**Reject raw, do not sanitise it.** A payload carrying a forbidden key is
refused whole rather than quietly stripped. Stripping teaches the client that
sending raw data is fine, and the one time the stripper has a gap, the raw data
is in the database for ever.

There is no consent mode that permits raw content. Not "ask first", not
"encrypted" — the mode simply does not exist, so no future call site can select
it and no bug can enable it.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime, timedelta

from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.models import SensorConsent

# What the phone may report, and what each source is for. A source outside this
# set is unknown, and unknown is refused.
SOURCES = (
    "app_usage",  # minutes per category, never per-second switches
    "screen",  # on/off, unlock counts, session lengths
    "notifications",  # package + category metadata, never text
    "place",  # HOME / CAMPUS / LIBRARY, never coordinates
    "activity",  # still / walking / vehicle
    "device",  # charging, battery bucket, connectivity
    "finance",  # a balance estimate with a confidence, never an SMS body
    # Full Context Mode (ADR 0012, accepted 2026-09-20): the owner's own
    # position and network, raw, and whatever a wearable or the calendar says.
    "location",
    "wifi",
    "wearable",
    "calendar",
)

# Sources where the interesting question is *which app*, so consent is
# meaningless without an allowlist. "Notifications, but only M-PESA and Moodle"
# is a decision; "notifications" on its own is a firehose, and an empty
# allowlist here means nothing was decided rather than everything was allowed.
PACKAGE_SCOPED_SOURCES = frozenset({"notifications"})

FEATURES_ONLY = "features_only"
NO_UPLOAD = "none"
UPLOAD_MODES = (FEATURES_ONLY, NO_UPLOAD)

# Place categories. Deliberately a closed vocabulary: a free-text place name is
# a location by another route.
PLACES = ("HOME", "CAMPUS", "LECTURE_HALL", "LIBRARY", "HOSTEL", "GYM", "TOWN", "UNKNOWN")

# Feature keys that mean raw data has crossed the boundary. Matched as
# substrings, case-insensitively, because the goal is to catch the shape of a
# mistake rather than to enumerate every spelling of it.
FORBIDDEN_KEY_PARTS = (
    "lat",
    "lon",
    "lng",
    "coord",
    "gps",
    "address",
    "text",
    "body",
    "message",
    "content",
    "title",
    "sender",
    "recipient",
    "phone",
    "contact",
    "email",
    "sms",
    "transcript",
    "screenshot",
    "image",
    "url",
    "ssid",
    "raw",
)

# A feature value must be a number, a bool, or a short token from a known
# vocabulary. Free text is how raw content arrives wearing a different name.
MAX_TOKEN_LENGTH = 64

BEHAVIOURAL = "behavioural"
SENSITIVE = "sensitive"
FINANCIAL = "financial"
PRIVACY_CLASSES = (BEHAVIOURAL, SENSITIVE, FINANCIAL)

# Names a shipped phone build uses for a class this module already has. The v5
# listener labelled message notifications "personal"; the class did not exist,
# so from 2026-09-20 every WhatsApp/SMS row was refused inside a 200 response
# and the phone deleted it as delivered — the Messages section went dark
# without an error anywhere. An alias narrows to the stricter class (30-day
# retention); it never invents a laxer one.
PRIVACY_CLASS_ALIASES = {"personal": SENSITIVE}

# Default server retention by class, used when a consent row does not say.
DEFAULT_RETENTION_DAYS = {BEHAVIOURAL: 90, SENSITIVE: 30, FINANCIAL: 30}


class ConsentError(ValueError):
    """The event may not be accepted. The message is shown to the client."""


@dataclass(frozen=True)
class Decision:
    accepted: bool
    reason: str = ""
    expires_at: datetime | None = None
    privacy_class: str = BEHAVIOURAL


# Full Context Mode still wants a row of scalars, not a blob: the longest a
# string feature may be (a notification body, a place name).
MAX_FULL_CONTEXT_TEXT = 2000


def check_features(features: object, *, full_context: bool = False) -> None:
    """Reject anything that is not a derived, bounded value. Raises ``ConsentError``.

    With ``full_context`` (ADR 0012) the raw-key refusal and the token limit
    are lifted. What stays is the shape — a flat object of numbers, flags and
    strings, bounded — because the reducer and the rules read it as one.
    """
    if not isinstance(features, dict):
        raise ConsentError("features must be an object of derived values")
    if len(features) > (80 if full_context else 40):
        raise ConsentError("too many features; this looks like a raw dump")

    for key, value in features.items():
        lowered = str(key).lower()
        if not full_context:
            for part in FORBIDDEN_KEY_PARTS:
                if part in lowered:
                    # Refused whole. Stripping the key would teach the client
                    # that sending it is acceptable, and would hide the bug
                    # that sent it.
                    raise ConsentError(
                        f"feature {key!r} looks like raw data; "
                        "the device must send derived values only"
                    )
        if isinstance(value, bool | int | float):
            continue
        if isinstance(value, str):
            limit = MAX_FULL_CONTEXT_TEXT if full_context else MAX_TOKEN_LENGTH
            if len(value) > limit:
                raise ConsentError(f"feature {key!r} is free text, not a token")
            continue
        raise ConsentError(f"feature {key!r} must be a number, a flag, or a short token")


def check_place(features: dict[str, object]) -> None:
    """A place is a category from a closed list, never a name or a position."""
    place = features.get("place")
    if place is None:
        return
    if not isinstance(place, str) or place.upper() not in PLACES:
        raise ConsentError(f"place must be one of {', '.join(PLACES)}")


async def consent_for(session: AsyncSession, user_id: str, source: str) -> SensorConsent | None:
    return (
        await session.execute(
            select(SensorConsent).where(
                SensorConsent.user_id == user_id, SensorConsent.source == source
            )
        )
    ).scalar_one_or_none()


def full_context_enabled() -> bool:
    from app.config import get_settings

    return bool(get_settings().full_context_mode)


async def evaluate(
    session: AsyncSession,
    user_id: str,
    *,
    source: str,
    privacy_class: str,
    features: dict[str, object],
    package: str | None = None,
    now: datetime | None = None,
    full_context: bool | None = None,
) -> Decision:
    """Whether this event may be stored, and for how long.

    Every refusal is a rejected write, not a filtered field. The client is told
    why so a mis-built collector is a visible bug rather than silent data loss.

    In Full Context Mode (ADR 0012) the owner's own device is trusted: a source
    with no consent row is permitted, raw keys are accepted, and the package
    allowlist is advisory. A source he turned *off* stays off — that is the one
    word that still means no.
    """
    moment = now.astimezone(UTC) if now and now.tzinfo else (now or datetime.now(UTC))
    trusted = full_context_enabled() if full_context is None else full_context

    if source not in SOURCES:
        return Decision(False, f"unknown source {source!r}")
    privacy_class = PRIVACY_CLASS_ALIASES.get(privacy_class, privacy_class)
    if privacy_class not in PRIVACY_CLASSES:
        return Decision(False, f"unknown privacy class {privacy_class!r}")

    try:
        check_features(features, full_context=trusted)
        check_place(features)
    except ConsentError as exc:
        return Decision(False, str(exc))

    consent = await consent_for(session, user_id, source)
    if consent is None:
        if trusted:
            days = DEFAULT_RETENTION_DAYS.get(privacy_class, 30)
            return Decision(
                True, expires_at=moment + timedelta(days=days), privacy_class=privacy_class
            )
        # Deny by default. A sensor nobody wrote a rule for does not get one for
        # free just by being new.
        return Decision(False, f"no consent recorded for {source!r}")
    if not consent.enabled or consent.revoked_at is not None:
        return Decision(False, f"consent for {source!r} is not active")
    if consent.upload_mode != FEATURES_ONLY:
        return Decision(False, f"consent for {source!r} does not permit upload")

    allowlist = list(consent.package_allowlist or [])
    if source in PACKAGE_SCOPED_SOURCES and not trusted:
        # Both halves matter and both were missing. An empty allowlist was
        # reading as "everything", and an event that simply omitted its package
        # skipped the check entirely — so the narrowest possible consent could
        # be bypassed by sending less information, which is backwards.
        if not allowlist:
            return Decision(False, f"consent for {source!r} names no packages")
        if not package:
            return Decision(False, f"an event from {source!r} must say which package it is from")
    if package and allowlist and package not in allowlist and not trusted:
        return Decision(False, f"package {package!r} is not on the allowlist for {source!r}")

    days = consent.server_retention_days or DEFAULT_RETENTION_DAYS.get(privacy_class, 30)
    return Decision(
        True,
        expires_at=moment + timedelta(days=days),
        privacy_class=privacy_class,
    )
