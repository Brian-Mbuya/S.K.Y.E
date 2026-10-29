package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * MESSAGE → CONSEQUENCE → SURFACE (pre-LLM hardening §1, 2026-09-25).
 *
 * A word in a group is not urgent because it says URGENT, and not quiet because
 * it is written quietly. Three things decide where it goes, and they are kept apart:
 *
 *  - **relevance**: does it touch one of his commitments? [Relevance.UNRELATED] (no class
 *    of that unit that day), [Relevance.INFORMATIONAL] (his class, but it says what he
 *    already expects), [Relevance.POTENTIALLY_RELEVANT] (an event he could add), or
 *    [Relevance.CHANGES_COMMITMENT] (a class is off, moved, in another room, added);
 *  - **confidence**: how sure the reading is. It starts from the reader's and drops for a
 *    hedge ("might", "TBC"); it is capped when someone else said otherwise. It decides how
 *    the word is *said* ("in LT2" or "Unconfirmed: in LT2") and softens the loudness by a
 *    step at most. It never makes a word loud;
 *  - **time to consequence**: how long until he must act, which is the leave time for the
 *    class it touches (his travel, not a flat lead). Minutes away is [Horizon.NOW], hours
 *    away is [Horizon.SOON], then later today, tomorrow and later. Once the class is over it
 *    is [Horizon.OVER].
 *
 * From those come the [Urgency] and the [Surface]:
 *  - an interrupt: the push, the wrist, and the top of his home screen;
 *  - a card he answers when he looks;
 *  - a line in HEARD;
 *  - nothing.
 *
 * It is read again every tick, so a change heard at night gets louder as its class comes
 * within reach, and goes quiet once the class is over.
 *
 * Pure: the same change, timetable and clock always give the same reading.
 */
object Consequence {
    enum class Relevance { UNRELATED, INFORMATIONAL, POTENTIALLY_RELEVANT, CHANGES_COMMITMENT }

    /** How far off the consequence is: when he must act, not when the message came. */
    enum class Horizon { OVER, NOW, SOON, TODAY, TOMORROW, LATER }

    /** Where a word goes: nowhere new, the HEARD log, a card he answers, or an interrupt. */
    enum class Surface { NONE, HEARD, REVIEW, INTERRUPT }

    data class Reading(
        val relevance: Relevance,
        val confidence: Double,
        val horizon: Horizon,
        /** When he must act on it: the leave time for the class it touches. Null when no clock is known. */
        val actBy: ZonedDateTime?,
        /** The start of the class it touches, as he would otherwise go to it. */
        val startsAt: ZonedDateTime?,
        /** When the commitment it touches is over; after that the word is history. */
        val endsAt: ZonedDateTime?,
        val urgency: Urgency,
        val surface: Surface,
        /** Sure enough to be said as a fact. Below it, the card says "Unconfirmed" and "check the group". */
        val sure: Boolean,
        /** What placed it, in words: the "why" behind the push, the card or the silence. */
        val why: List<String>,
    )

    /** At or above this a reading is said as a fact. A model's reading (≤ 0.7) never gets there alone. */
    const val SURE = 0.75

    /** He must act within this many minutes: now. */
    const val NOW_MINUTES = 20L

    /** A class this far under way is still "now": the room it moved to is where he should be. */
    const val NOW_INTO_CLASS_MINUTES = 30L

    /** He must act within this many hours: soon. That is an interrupt. */
    const val SOON_HOURS = InterventionEngine.CHANGE_URGENT_HOURS

    /** His leave time when his travel is not known: this long before the start. */
    const val DEFAULT_LEAD_MINUTES = 30L

    /** What a hedge ("might", "TBC", "I heard") takes off the confidence. */
    const val HEDGE_PENALTY = 0.25

    /** Two people said different things: neither reading is sure. */
    const val CONTESTED_CAP = 0.5

    /** How long an extra class or an event lasts when only its start is known. */
    const val ASSUMED_HOURS = 2L

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    // --- how sure ---------------------------------------------------------------------------

    private val HEDGE =
        Regex(
            """\b(might|maybe|perhaps|possibly|probably|likely|tentative(?:ly)?|not (?:yet )?(?:sure|confirmed|official)|yet to be (?:confirmed|communicated|announced)|to be (?:confirmed|communicated|announced|advised)|tb[acd]|i think|i guess|i heard|rumou?rs?|labda|pengine|huenda)\b""",
        )

    /** The hedge a message carries ("might", "TBC", "labda"), or null when it is said plainly. */
    fun hedge(text: String): String? = HEDGE.find(text.lowercase(Locale.ROOT))?.value

    /** A room or a time that is not settled yet ("venue TBA", "time will be communicated"). */
    private val UNSETTLED =
        Regex(
            """\b(venue|room|hall|class|lecture|time)\b[^.!?\n]{0,40}?\b(tb[acd]|to be (?:confirmed|communicated|announced|advised|shared)|will be (?:communicated|announced|shared|sent|posted|updated|confirmed)|not (?:yet )?(?:confirmed|decided|known|settled|sure)|yet to be (?:confirmed|communicated|announced|decided)|might change|may change)\b""",
        )

    /**
     * What a message leaves unsettled about a class: "venue" or "time". This covers
     * "COSC 434 venue TBA", which names no room and so is not a change, but does mean
     * he should not just walk to the usual room. It rides on the class's own card.
     */
    fun unsettled(text: String): String? {
        val m = UNSETTLED.find(text.lowercase(Locale.ROOT)) ?: return null
        return if (m.groupValues[1] == "time") "time" else "venue"
    }

    // --- one word against the timetable ---------------------------------------------------

    /**
     * What [change] means for him at [now]. [timetable] is his week without the changes
     * applied, and [accepted] is the changes he has accepted: the class as he now expects
     * it is the timetable with those applied. [leaveAt] turns a class start into his leave
     * time. [contestedBy] names someone who said otherwise ("Silvia said it is on at 12:40").
     */
    fun assess(
        change: ScheduleChange,
        timetable: List<CachedSlot>,
        accepted: List<ScheduleChangeRow>,
        now: ZonedDateTime,
        leaveAt: (ZonedDateTime) -> ZonedDateTime = { it.minusMinutes(DEFAULT_LEAD_MINUTES) },
        contestedBy: String? = null,
        /** Words still waiting on him: an extra class proposed but not yet accepted is a class a later word can be about. */
        pending: List<ScheduleChangeRow> = emptyList(),
    ): Reading {
        val why = mutableListOf<String>()
        val zone = now.zone
        val weekday = change.date.dayOfWeek.value - 1
        val dayName = change.date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        fun at(t: LocalTime): ZonedDateTime = change.date.atTime(t).atZone(zone)
        fun startOf(s: CachedSlot) = runCatching { at(LocalTime.parse(s.startTime)) }.getOrNull()
        fun endOf(s: CachedSlot): ZonedDateTime? {
            val start = startOf(s) ?: return null
            val end = runCatching { at(LocalTime.parse(s.endTime)) }.getOrNull()
            return if (end != null && end.isAfter(start)) end else start.plusHours(ASSUMED_HOURS)
        }
        // The class as he now expects it; failing that, as it was before a change took it away.
        val expected = ClassChanges.apply(timetable, change.date, accepted).filter { it.weekday == weekday && sameUnit(it.courseCode, change.unit) }
        val extras = (accepted + pending.map { it.copy(status = ScheduleChangeRow.ACCEPTED) }).filter { it.kind == ScheduleChange.Kind.EXTRA.name }
        val before = ClassChanges.apply(timetable, change.date, extras).filter { it.weekday == weekday && sameUnit(it.courseCode, change.unit) }
        val touched = expected.ifEmpty { before }.minByOrNull { it.startTime }
        val clock = change.time

        var start: ZonedDateTime? = null
        var end: ZonedDateTime? = null
        val relevance: Relevance =
            when (change.kind) {
                ScheduleChange.Kind.CANCELLED, ScheduleChange.Kind.VENUE, ScheduleChange.Kind.MOVED -> {
                    val s = touched?.let(::startOf)
                    val e = touched?.let(::endOf)
                    if ((touched == null || s == null || e == null) && clock != null && change.kind != ScheduleChange.Kind.CANCELLED) {
                        // A time and a room for a unit on a day it does not meet: a class he did not
                        // have, so an extra one — not someone else's class.
                        start = at(clock)
                        end = at(clock).plusHours(ASSUMED_HOURS)
                        why += "no ${change.unit} class on $dayName: read as one at ${clock.format(CLOCK)}"
                        Relevance.CHANGES_COMMITMENT
                    } else if (touched == null || s == null || e == null) {
                        why += "${change.unit} has no class on $dayName"
                        Relevance.UNRELATED
                    } else {
                        start = s
                        end = e
                        if (change.kind == ScheduleChange.Kind.MOVED && clock != null) {
                            // A move touches both times: the old one (he must not go then) and the new.
                            val moved = at(clock)
                            start = minOf(s, moved)
                            end = maxOf(e, moved.plus(Duration.between(s, e)))
                        }
                        when {
                            change.kind == ScheduleChange.Kind.VENUE && sameRoom(change.venue, touched.venue) ->
                                Relevance.INFORMATIONAL.also { why += "${touched.venue} is already where he expects it" }
                            change.kind == ScheduleChange.Kind.MOVED && clock == s.toLocalTime() && (change.venue == null || sameRoom(change.venue, touched.venue)) ->
                                Relevance.INFORMATIONAL.also { why += "${s.format(CLOCK)} is already when he expects it" }
                            change.kind == ScheduleChange.Kind.CANCELLED && expected.isEmpty() ->
                                Relevance.INFORMATIONAL.also { why += "already off in his plan" }
                            else -> Relevance.CHANGES_COMMITMENT
                        }
                    }
                }
                ScheduleChange.Kind.EXTRA -> {
                    start = clock?.let(::at)
                    end = start?.let { s -> change.end?.let(::at)?.takeIf { it.isAfter(s) } ?: s.plusHours(ASSUMED_HOURS) }
                    if (clock != null && expected.any { startOf(it)?.toLocalTime() == clock }) {
                        why += "${change.unit} at ${clock.format(CLOCK)} is already in his plan"
                        Relevance.INFORMATIONAL
                    } else Relevance.CHANGES_COMMITMENT
                }
                ScheduleChange.Kind.ASSESSMENT -> {
                    start = clock?.let(::at)
                    end = start?.plusHours(ASSUMED_HOURS)
                    Relevance.CHANGES_COMMITMENT
                }
                // Not a class of his: something he could add. Never an interrupt.
                ScheduleChange.Kind.EVENT -> {
                    start = clock?.let(::at)
                    end = start?.plusHours(ASSUMED_HOURS)
                    why += "an event, not a class: his to add or not"
                    Relevance.POTENTIALLY_RELEVANT
                }
            }

        // What it lands on: another class of his at the same time (an extra class, or a move).
        if (relevance == Relevance.CHANGES_COMMITMENT && start != null && end != null && change.kind in setOf(ScheduleChange.Kind.EXTRA, ScheduleChange.Kind.MOVED)) {
            val movedFrom = if (change.kind == ScheduleChange.Kind.MOVED) touched else null
            val newStart = clock?.let(::at) ?: start
            val newEnd = if (change.kind == ScheduleChange.Kind.MOVED && touched != null) newStart.plus(Duration.between(startOf(touched)!!, endOf(touched)!!)) else end
            ClassChanges.apply(timetable, change.date, accepted)
                .filter { it.weekday == weekday && it !== movedFrom && !(sameUnit(it.courseCode, change.unit) && movedFrom != null) }
                .firstOrNull { s -> val a = startOf(s); val b = endOf(s); a != null && b != null && a.isBefore(newEnd) && newStart.isBefore(b) && !(sameUnit(s.courseCode, change.unit) && a == newStart) }
                ?.let { other -> why += "clashes with ${other.courseCode} at ${startOf(other)!!.format(CLOCK)}" }
        }

        // When he must act: leave for it (a leave time never after the start).
        val actBy = start?.let { s -> leaveAt(s).let { l -> if (l.isAfter(s)) s else l } }
        val today = now.toLocalDate()
        val horizon =
            when {
                change.date.isBefore(today) -> Horizon.OVER
                end != null && !now.isBefore(end) -> Horizon.OVER
                actBy != null && !actBy.isAfter(now.plusMinutes(NOW_MINUTES)) && start!!.plusMinutes(NOW_INTO_CLASS_MINUTES).isAfter(now) -> Horizon.NOW
                actBy != null && actBy.isBefore(now.plusHours(SOON_HOURS)) && start!!.plusMinutes(NOW_INTO_CLASS_MINUTES).isAfter(now) -> Horizon.SOON
                change.date == today -> Horizon.TODAY
                change.date == today.plusDays(1) -> Horizon.TOMORROW
                else -> Horizon.LATER
            }
        why +=
            when (horizon) {
                Horizon.OVER -> "over" + (end?.takeIf { change.date == today }?.let { " at ${it.format(CLOCK)}" } ?: " — $dayName has passed")
                Horizon.NOW -> if (start != null && !start.isAfter(now)) "under way since ${start.format(CLOCK)}" else "act now: leave by ${actBy!!.format(CLOCK)}"
                Horizon.SOON -> "act within ${Duration.between(now, actBy!!).toMinutes()} min: leave by ${actBy.format(CLOCK)}"
                Horizon.TODAY -> if (start != null && !start.isAfter(now)) "under way since ${start.format(CLOCK)}" else "later today" + (actBy?.let { ": leave by ${it.format(CLOCK)}" } ?: "")
                Horizon.TOMORROW -> "tomorrow"
                Horizon.LATER -> "$dayName: nothing to do before then"
            }

        var confidence = change.confidence
        hedge(change.excerpt)?.let { h ->
            confidence -= HEDGE_PENALTY
            why += "hedged: “$h”"
        }
        contestedBy?.let { c ->
            confidence = minOf(confidence, CONTESTED_CAP)
            why += "contested: $c"
        }
        confidence = confidence.coerceIn(0.0, 1.0)
        val sure = confidence >= SURE

        val urgency =
            when {
                horizon == Horizon.OVER || relevance == Relevance.UNRELATED || relevance == Relevance.INFORMATIONAL -> Urgency.NONE
                relevance == Relevance.POTENTIALLY_RELEVANT -> if (horizon == Horizon.LATER) Urgency.LOW else Urgency.NORMAL
                else ->
                    when (horizon) {
                        Horizon.NOW -> Urgency.URGENT
                        Horizon.SOON -> if (sure) Urgency.URGENT else Urgency.HIGH
                        Horizon.TODAY -> if (sure) Urgency.HIGH else Urgency.NORMAL
                        Horizon.TOMORROW -> if (sure) Urgency.NORMAL else Urgency.LOW
                        Horizon.LATER -> Urgency.LOW
                        Horizon.OVER -> Urgency.NONE
                    }
            }
        val surface =
            when {
                urgency == Urgency.NONE -> Surface.HEARD
                urgency >= Urgency.HIGH -> Surface.INTERRUPT
                else -> Surface.REVIEW
            }
        return Reading(relevance, confidence, horizon, actBy, start, end, urgency, surface, sure, why)
    }

    // --- one word against the others ----------------------------------------------------------

    /** What happened to a word when it came in. */
    enum class Outcome {
        /** News: a new card. */
        NEW,

        /** The same news again (a forward, a repost, a second group): no new card, no second push. */
        DUPLICATE,

        /** A newer word that replaces an open card: the old card goes, this one says what changed. */
        SUPERSEDES,

        /** It says otherwise than a change he already accepted: a card that says so. */
        CONTRADICTS_ACCEPTED,

        /** It says what he already expects: HEARD only. Any open card it contradicts goes. */
        RESTATES,

        /** About a class already over: HEARD only. */
        OVER,

        /** About a class he does not have that day: HEARD only. */
        NOT_HIS,
    }

    data class Intake(
        val outcome: Outcome,
        val reading: Reading,
        /** Open proposals this word replaces. */
        val supersede: List<Long> = emptyList(),
        /** The earlier word it repeats or answers. */
        val against: ScheduleChangeRow? = null,
    ) {
        /** Worth keeping as a proposal, which is to say a card. */
        val keep: Boolean
            get() = outcome == Outcome.NEW || outcome == Outcome.SUPERSEDES || outcome == Outcome.CONTRADICTS_ACCEPTED
    }

    /**
     * One word as it comes in. [same] is every row already on record for this unit and day,
     * in any state. It is a duplicate if it repeats a live word or one he answered, it
     * replaces an open word it contradicts, and it is flagged when it contradicts one he
     * accepted. After that it is read against the clock.
     */
    fun intake(
        change: ScheduleChange,
        timetable: List<CachedSlot>,
        accepted: List<ScheduleChangeRow>,
        same: List<ScheduleChangeRow>,
        now: ZonedDateTime,
        leaveAt: (ZonedDateTime) -> ZonedDateTime = { it.minusMinutes(DEFAULT_LEAD_MINUTES) },
    ): Intake {
        val rows = same.filter { sameUnit(it.unit, change.unit) && it.date == change.date.toString() }
        val repeat =
            rows.firstOrNull { r ->
                r.kind == change.kind.name && r.time == change.time?.toString() && sameRoom(r.venue, change.venue) &&
                    // Answered already: his answer is about the event, not about who said it (2026-10-07,
                    // his repair notes, Z: "an event ignored in one group stays ignored when another
                    // group reposts it"). It used to ask again when anyone else repeated it.
                    r.status in setOf(ScheduleChangeRow.PROPOSED, ScheduleChangeRow.ACCEPTED, ScheduleChangeRow.IGNORED)
            }
                // An event under another name or from another group is still the one event, asked about once.
                ?: same.firstOrNull { r -> sameEvent(change, r) && r.status in setOf(ScheduleChangeRow.PROPOSED, ScheduleChangeRow.ACCEPTED, ScheduleChangeRow.IGNORED) }
        val live = rows.filter { it.status == ScheduleChangeRow.PROPOSED || it.status == ScheduleChangeRow.ACCEPTED }
        val against = live.filter { conflicts(change, it) }
        val openAgainst = against.filter { it.status == ScheduleChangeRow.PROPOSED }
        val acceptedAgainst = against.firstOrNull { it.status == ScheduleChangeRow.ACCEPTED }
        // Someone else said otherwise: the newer word leads, but neither is sure.
        val contest = against.filter { who(it.source) != who(change.source) }.maxByOrNull { it.createdAt }?.let { "${who(it.source)} said ${said(it)}" }
        val reading = assess(change, timetable, accepted, now, leaveAt, contestedBy = contest, pending = rows.filter { it.status == ScheduleChangeRow.PROPOSED })
        return when {
            repeat != null -> Intake(Outcome.DUPLICATE, reading.copy(surface = Surface.NONE, why = reading.why + "already heard (${repeat.status})"), against = repeat)
            reading.horizon == Horizon.OVER -> Intake(Outcome.OVER, reading)
            reading.relevance == Relevance.UNRELATED -> Intake(Outcome.NOT_HIS, reading)
            reading.relevance == Relevance.INFORMATIONAL -> Intake(Outcome.RESTATES, reading, supersede = openAgainst.map { it.id }, against = openAgainst.maxByOrNull { it.createdAt })
            acceptedAgainst != null -> Intake(Outcome.CONTRADICTS_ACCEPTED, reading, supersede = openAgainst.map { it.id }, against = acceptedAgainst)
            openAgainst.isNotEmpty() -> Intake(Outcome.SUPERSEDES, reading, supersede = openAgainst.map { it.id }, against = openAgainst.maxByOrNull { it.createdAt })
            else -> Intake(Outcome.NEW, reading)
        }
    }

    /**
     * Two words about the same class on the same day that cannot both be true: off
     * against a time or a room, two different times, two different rooms. An extra class
     * and a cancellation can both be true (a make-up the same day), and so can two events.
     */
    fun conflicts(change: ScheduleChange, row: ScheduleChangeRow): Boolean =
        conflicts(change.kind.name, change.unit, change.date.toString(), change.time?.toString(), change.venue, row.kind, row.unit, row.date, row.time, row.venue)

    fun conflicts(a: ScheduleChangeRow, b: ScheduleChangeRow): Boolean = a.id != b.id && conflicts(a.kind, a.unit, a.date, a.time, a.venue, b.kind, b.unit, b.date, b.time, b.venue)

    private fun conflicts(ka: String, ua: String, da: String, ta: String?, va: String?, kb: String, ub: String, db: String, tb: String?, vb: String?): Boolean {
        if (!sameUnit(ua, ub) || da != db) return false
        val off = ScheduleChange.Kind.CANCELLED.name
        val moved = ScheduleChange.Kind.MOVED.name
        val room = ScheduleChange.Kind.VENUE.name
        val classWords = setOf(off, moved, room)
        if (ka !in classWords || kb !in classWords) return false
        return when {
            ka == off && kb == off -> false
            ka == off || kb == off -> true
            ka == moved && kb == moved -> ta != tb || (va != null && vb != null && !sameRoom(va, vb))
            ka == room && kb == room -> !sameRoom(va, vb)
            else -> va != null && vb != null && !sameRoom(va, vb)
        }
    }

    // --- said ---------------------------------------------------------------------------------

    /**
     * Who said it: "Kelvin" out of "EB1/CS/23 · Kelvin · read by the Dell" or a notification's
     * "EB1/CS/23 (3 messages): Kelvin"; the group when there is no sender. Two words from the
     * same person are a correction, and from two people a contest.
     */
    fun who(source: String): String {
        val parts = source.replace(MESSAGE_COUNT, "").split(" · ").map { it.trim() }.filter { it.isNotBlank() && it != "read by the Dell" }
        val first = parts.getOrNull(1) ?: parts.firstOrNull() ?: return "someone"
        return if (": " in first) first.substringAfter(": ").trim().ifBlank { first } else first
    }

    private val MESSAGE_COUNT = Regex("""\s*\(\d+ (?:new )?messages?\)""")

    /**
     * Who said otherwise about [row]'s class, if anyone did: a different person's word it
     * replaced or that he accepted, or, against an "it's off", someone confirming it is on
     * after it ([confirmed]: when, and "Silvia confirmed it at 12:40").
     */
    fun contest(row: ScheduleChangeRow, siblings: List<ScheduleChangeRow>, confirmed: Pair<Long, String>? = null): String? {
        val other =
            siblings
                .filter { it.status != ScheduleChangeRow.IGNORED && it.status != ScheduleChangeRow.EXPIRED && conflicts(row, it) && who(it.source) != who(row.source) }
                .maxByOrNull { it.createdAt }
        if (other != null) return "${who(other.source)} said ${said(other)}"
        if (row.kind == ScheduleChange.Kind.CANCELLED.name && confirmed != null && confirmed.first > row.createdAt) return confirmed.second
        return null
    }

    /** The word [row] replaced, or the one he accepted that it contradicts, from anyone. */
    fun earlier(row: ScheduleChangeRow, siblings: List<ScheduleChangeRow>): ScheduleChangeRow? =
        siblings
            .filter { (it.status == ScheduleChangeRow.SUPERSEDED || it.status == ScheduleChangeRow.ACCEPTED) && it.createdAt <= row.createdAt && conflicts(row, it) }
            .maxByOrNull { it.createdAt }

    /** What a row said, short: "no class", "14:00", "in LT2", "14:00 in LT2". */
    fun said(row: ScheduleChangeRow): String =
        when (row.kind) {
            ScheduleChange.Kind.CANCELLED.name -> "no class"
            ScheduleChange.Kind.VENUE.name -> "in ${row.venue ?: "another room"}"
            else -> listOfNotNull(row.time, row.venue?.let { "in $it" }).joinToString(" ").ifBlank { row.kind.lowercase() }
        }

    fun sameUnit(a: String, b: String): Boolean = a.replace(" ", "").equals(b.replace(" ", ""), ignoreCase = true)

    // --- one event, many words (2026-10-01) ---------------------------------------------------

    /**
     * Two words about one event: the same day, the same start, the same room — or, where one names no
     * room, a name in common. The name alone is not the test: on 1 Oct one poster came back as "Career
     * Talk", "GDG Career Talk" and "Inside the Recruiter's Mind", and the groups it was read in stood in
     * for a name ("GDG Chuka Main"), seven cards for two Saturday events.
     */
    fun sameEvent(a: ScheduleChangeRow, b: ScheduleChangeRow): Boolean =
        a.id != b.id && sameEvent(a.kind, a.unit, a.date, a.time, a.venue, b.kind, b.unit, b.date, b.time, b.venue)

    fun sameEvent(change: ScheduleChange, row: ScheduleChangeRow): Boolean =
        sameEvent(change.kind.name, change.unit, change.date.toString(), change.time?.toString(), change.venue, row.kind, row.unit, row.date, row.time, row.venue)

    private fun sameEvent(ka: String, ua: String, da: String, ta: String?, va: String?, kb: String, ub: String, db: String, tb: String?, vb: String?): Boolean {
        val event = ScheduleChange.Kind.EVENT.name
        if (ka != event || kb != event || da != db || ta == null || ta != tb) return false
        if (va != null && vb != null) return oneRoom(va, vb)
        return sameUnit(ua, ub) || nameWords(ua).intersect(nameWords(ub)).isNotEmpty()
    }

    /** "SGT 1", "BSL 003", "LT-2": a room's code, whatever is written around it. */
    private val ROOM_CODE = Regex("""\b([A-Z]{1,6})\s*-?\s*(\d{1,4}[A-Z]?)\b""")

    /** "Business Centre, BSL 003" and "BSL 003" are one room; "LT 2" and "LT 21" are two. */
    private fun oneRoom(a: String, b: String): Boolean {
        fun codes(s: String) = ROOM_CODE.findAll(s.uppercase(Locale.ROOT)).map { it.groupValues[1] + it.groupValues[2] }.toSet()
        val (ca, cb) = codes(a) to codes(b)
        return if (ca.isNotEmpty() && cb.isNotEmpty()) ca.intersect(cb).isNotEmpty() else sameRoom(a, b)
    }

    private val NAME_FILLER = setOf("THE", "AND", "WITH", "TALK", "EVENT", "MEETING", "SESSION", "MAIN", "TEAM", "CORE", "CLUB", "GROUP")

    private fun nameWords(s: String): Set<String> =
        Regex("""\p{L}{4,}""").findAll(s.uppercase(Locale.ROOT)).map { it.value }.filter { it !in NAME_FILLER }.toSet()

    /** The chat a word came from: "GDG Chuka Main" out of "GDG Chuka Main · Kelvin" or "GDG Chuka Main (3 messages): Kelvin". */
    fun chatOf(source: String): String = source.replace(MESSAGE_COUNT, "").split(" · ").first().substringBefore(": ").trim()

    /** The event's name is only the group it was read in — the rule reader's stand-in when a poster names none. */
    fun namedForChat(row: ScheduleChangeRow): Boolean {
        // A plan with someone is named for them on purpose ("With michelle.kobe", 2026-10-10): not a group's name to
        // replace with its latest headline — that turned Michelle's 16:00 into "Yeah definitely".
        if (row.unit.startsWith(PLAN_PREFIX)) return false
        fun tidy(s: String) = s.uppercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{N}]+"""), "")
        val (name, chat) = tidy(row.unit) to tidy(chatOf(row.source))
        return name.isNotEmpty() && chat.isNotEmpty() && (chat.contains(name) || name.contains(chat))
    }

    /** How a plan from a one-to-one chat is named ([com.jarvis.app.brain.ChatRead.plan]). */
    const val PLAN_PREFIX = "With "

    /** A word from a one-to-one chat: its chat and its sender are the same person. */
    fun fromDirectChat(row: ScheduleChangeRow): Boolean {
        val chat = chatOf(row.source).trim()
        val who = row.source.substringAfter(" · ", "").trim()
        return chat.isNotEmpty() && chat.equals(who, ignoreCase = true)
    }

    /**
     * One card per event: of the open words that are one event ([sameEvent]), the one with a real name
     * rather than a group's, then the surest, then the fullest name, speaks for the rest. The others wait
     * behind it and close when he answers it ([ClassChangeIntake.closeTwins]).
     */
    fun oneCardPerEvent(rows: List<ScheduleChangeRow>): List<ScheduleChangeRow> {
        val kept = mutableListOf<ScheduleChangeRow>()
        for (row in rows.sortedWith(compareBy<ScheduleChangeRow>({ namedForChat(it) }, { -it.confidence }, { -it.unit.trim().length }, { it.createdAt }))) {
            if (kept.none { sameEvent(it, row) }) kept += row
        }
        val ids = kept.map { it.id }.toSet()
        return rows.filter { it.id in ids }
    }

    /** "LT 2", "LT-2" and "lt2" are one room. Two unknown rooms are the same; a room is not the same as none. */
    fun sameRoom(a: String?, b: String?): Boolean {
        if (a == null || b == null) return a == b
        fun tidy(s: String) = s.uppercase(Locale.ROOT).replace(Regex("""[\s-]+"""), "")
        return tidy(a) == tidy(b)
    }

    /** The class a heads-up is about: the next meeting of [unit] that has not ended, on [said] if a day was named. */
    fun occurrence(unit: String, slots: List<CachedSlot>, now: ZonedDateTime, said: LocalDate?): ScheduleEngine.Slot? =
        (0L..6L)
            .flatMap { d -> ScheduleEngine.today(slots, now.plusDays(d)) }
            .firstOrNull { it.code.equals(unit, ignoreCase = true) && it.end.isAfter(now) && (said == null || it.start.toLocalDate() == said) }
}
