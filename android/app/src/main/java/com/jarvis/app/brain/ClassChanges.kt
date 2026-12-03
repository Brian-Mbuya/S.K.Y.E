package com.jarvis.app.brain

import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/** A change to the timetable that a message announced, waiting for one tap. */
data class ScheduleChange(
    val kind: Kind,
    val unit: String,
    /** The day it applies to; the next day that unit meets when the message did not say. */
    val date: LocalDate,
    /** The new start, for MOVED and EXTRA; the time of an ASSESSMENT. */
    val time: LocalTime?,
    val venue: String?,
    /** "CS Year 4 · Kelvin" — where it came from, never the whole message. */
    val source: String,
    /** The sentence that said so. */
    val excerpt: String,
    val confidence: Double,
    /** When it ends, when the message gave a range ("10:00 AM – 1:00 PM"); else the class's own length, or two hours. */
    val end: LocalTime? = null,
) {
    enum class Kind {
        CANCELLED,
        MOVED,
        VENUE,
        EXTRA,
        ASSESSMENT,
        /** Not a class: a club meeting, a talk, a match — [unit] is its name ("Rotaract"). */
        EVENT,
    }

    /** "COSC 434 on Monday: cancelled" — the card's one line. */
    val headline: String
        get() = headline(null)

    /** The card's line, with "today" / "tomorrow" in place of the day's name when [today] says so. */
    fun headline(today: LocalDate?): String {
        val day =
            when (date) {
                today -> "today"
                today?.plusDays(1) -> "tomorrow"
                else -> date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
            }
        return when (kind) {
            Kind.CANCELLED -> "$unit $day: no class?"
            Kind.MOVED -> "$unit $day moved to ${time?.toString() ?: "?"}${venue?.let { " in $it" } ?: ""}?"
            Kind.VENUE -> "$unit $day in ${venue ?: "?"}?"
            Kind.EXTRA -> "Extra $unit $day at ${time?.toString() ?: "?"}${end?.let { "–$it" } ?: ""}${venue?.let { " in $it" } ?: ""}?"
            Kind.ASSESSMENT -> "$unit CAT/test $day${time?.let { " at $it" } ?: ""}?"
            Kind.EVENT -> "Add $unit, $day ${time?.toString() ?: ""}${venue?.let { " at $it" } ?: ""}?".replace("  ", " ")
        }
    }
}

/**
 * Class changes, read off the messages that announce them (§ "WhatsApp
 * messages about classes to reorganise my schedule", 2026-09-21). No model:
 * a unit code the phone knows, a word that means cancelled / moved /
 * venue / make-up / CAT, and the day and time the way the capture bar reads
 * them. What it finds is a *proposal* — one tap accepts it, and only then
 * does the timetable bend. Wrong guesses cost one "Ignore".
 *
 * Pure Kotlin so every phrasing that matters is pinned on the JVM.
 */
object ClassChanges {
    private val UNIT = Regex("""\b([a-z]{3,4})\s?-?\s?(\d{3})\b""")
    private val BARE_UNIT = Regex("""\b(\d{3})\b""")
    private val ROOM = Regex("""\b((?:srp|bsl|bsr|lt|lh|elh|msb|csb|lab)\s?[a-z]?\d{1,4}[a-z]?)\b""")

    /** A room's shape: a few letters, then a number — "SGT1", "SGT 1", "LT-2", "SRP B01A". */
    private const val ROOM_SHAPE = """([a-z]{1,5}\s?-?\s?[a-z]?\d{1,4}[a-z]?)"""

    /**
     * A room named by what is said around it, whatever its building
     * (2026-09-25: "Cosc 472 venue will be SGT1 ....10AM" was missed because
     * SGT was not on the list of buildings).
     */
    private val ROOM_AFTER_CUE =
        Regex("""\b(?:venue|room|hall)\s*(?:is|will be|shall be|has been|changed to|moved to|now|:|-|=)?\s*(?:changed to|moved to|now|at|in)?\s*""" + ROOM_SHAPE + """\b""")
    private val ROOM_AFTER_IN = Regex("""\b(?:meet in|be in|now in|moved to|shifted to|in)\s+""" + ROOM_SHAPE + """\b""")
    // "No 1pm class", "no cosc 434 class", "we won't have class" (2026-09-28: "No 1pm class cosc 434" read as group work).
    private val CANCEL =
        Regex(
            """\b(no (?:\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?\s+)?(?:[a-z]{3,4}\s?-?\d{3}\s+)?(?:class(?:es)?|lecture|lesson|session|lec\b)|no [a-z]{3,4}\s?-?\d{3}(?=\s*(?:[,.!;]|$|today|leo|tomorrow|kesho|this week))|cancel+ed|cancel|not (?:be )?(?:coming|there|in|available|happening|holding)|won'?t (?:be|make it|hold)|won'?t have (?:a )?(?:class|lecture)|will not (?:be|hold)|will not have (?:a )?(?:class|lecture)|there(?:'s| is| will be) no (?:class|lecture)|off today|is off|postponed|hakuna (?:class|lecture|darasa|lec)|(?:class|lecture|lec) haiko|haiko|haitakuwa|imeahirishwa)""",
        )
    private val CLASS_WORD = Regex("""\b(class(?:es)?|lecture|lesson|session|lec)\b""")
    /** "S 207 for COSC 435 class!": a room said first, then what it is for. */
    private val ROOM_FOR = Regex("""^\s*""" + ROOM_SHAPE + """\s+for\b""")
    private val BARE_NOISE =
        Regex("""\b(today|tonight|tomorrow|kesho|leo|monday|tuesday|wednesday|thursday|friday|saturday|sunday|at|from|in|is|will|be|the|class|classes|lecture|lec|venue|room|on|and|by|morning|evening|afternoon)\b""")

    /** Nothing but a unit, a day, a time and maybe a room: the shape of a class rep's announcement. */
    fun bare(low: String): Boolean {
        val rest =
            low.replace(UNIT, " ")
                .replace(Regex("""\b\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm|a\.m\.|p\.m\.)?(?![\d])"""), " ")
                .replace(ROOM, " ")
                .replace(BARE_NOISE, " ")
                .replace(Regex("""[^a-z]+"""), " ")
                .trim()
        return low.length <= 80 && (rest.isEmpty() || rest.split(' ').size <= 1)
    }

    private val GROUP_CHAT = Regex("""\b(group\s*work|group\s*\d+|project|team|discussion|study group)\b""")
    private val MOVE = Regex("""\b(moved|shifted|rescheduled|pushed|changed|instead|starts? at|will (?:now )?be at|now at|is now|postponed (?:to|till|until)|brought forward|imeahirishwa (?:hadi|mpaka)|imesogezwa|imehamishwa|imerudishwa)\b""")
    /** Who teaches: "lecturer won't make it today" is about the class, though it never says class. */
    private val TEACHER = Regex("""\b(lecturer|lec|mwalimu|madam|madame|tutor|dr|prof|professor)\b""")
    /** "moved from Friday to Monday": the day it was is not the day it is. */
    private val FROM_DAY = Regex("""\bfrom\s+(?:today|tomorrow|kesho|leo|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""", RegexOption.IGNORE_CASE)
    private val VENUE = Regex("""\b(venue|room|hall|lab|meet in|(?:we(?:'ll| will)|will|now) be in|shifted to|is in)\b""")
    /** "We (might) have COSC 434 …", "COSC 434 physically", "in person": a class being held, said by the class. */
    private val HAVE_CLASS = Regex("""\b(?:we|you|there)(?:'ll|\s+(?:will|might|may|shall|could|should|would))?\s+(?:have|be having|be)\b|\b(?:physical(?:ly)?|in[- ]person|face[- ]to[- ]face)\b""")

    private val EXTRA = Regex("""\b(make[- ]?up|extra (?:class|lecture|session)|additional (?:class|lecture)|double (?:class|lecture)|recovery (?:class|lecture))\b""")
    private val ASSESS = Regex("""\b(cat\s?\d?|test|quiz|exam|assignment)\b""")

    /**
     * An invitation to an online meeting (2026-11-13): the class group forwarded the university conference's invite for
     * COSC 451, Friday 07:30. It was filed as "COSC 451 CAT/test Friday 07:30": a CAT on his list and no class on his
     * day. An invite is the class, held online, at the time it gives; only a word that can mean nothing else (CAT, quiz,
     * exam) makes it an assessment.
     */
    private val INVITE = Regex("""\b(join (?:the )?meeting|you are invited|web conferenc\w*|meeting name|meeting id|zoom meeting|teams meeting|use this link|join (?:via|using|with) (?:the |this )?link)\b|meet\.google""")
    private val LINK_CUE = Regex("""\b(?:use|using|via|with|on|through) (?:this|the|that|the same) link\b""")
    private val ASSESS_SURE = Regex("""\b(cat\s?\d?|quiz|exam)\b""")

    /** "No classes this week", "all lectures are off tomorrow", "hakuna masomo kesho": every class, not one. */
    private val BLANKET =
        Regex(
            """\b(no (?:more )?(?:class(?:es)?|lectures?|lessons?)|all (?:the |our )?(?:class(?:es)?|lectures?|lessons?) (?:are |have been |will be )?(?:cancel\w*|off|postponed|suspended)|hakuna (?:class|lecture|masomo)|lecturers? (?:are |is )?(?:on strike|not coming))\b""",
        )

    /**
     * A cancellation of every class in a span (2026-10-27, the feature check #8): "no classes this week" named no unit, so
     * [detect] dropped it, or pinned it on a unit from the chat's earlier talk. Now each class in the span it names gets its
     * own proposal card — never applied by itself: one tap per class, or all at once from the cards. A line that names a
     * unit is [detect]'s; one taken back ("jk") is nothing.
     */
    fun blanket(raw: String, slots: List<CachedSlot>, today: LocalDate, source: String, changes: List<ScheduleChangeRow> = emptyList()): List<ScheduleChange> {
        val text = MessageText.normalize(raw)
        val low = text.lowercase(Locale.ROOT)
        if (!BLANKET.containsMatchIn(low)) return emptyList()
        if (Regex("""\b(just kidding|jk|kidding|utani tu|natania)\b""").containsMatchIn(low)) return emptyList()
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        if (unitIn(low, units) != null) return emptyList()
        // "Next week" starts on Monday; otherwise the span starts today (NotGoing reads "this week", "tomorrow", "until Friday").
        val nextWeek = Regex("""\bnext\s+week\b|\bwiki ijayo\b""").containsMatchIn(low)
        val tomorrowOnly = Regex("""\btomorrow\b|\bkesho\b""").containsMatchIn(low) && !Regex("""\b(today|leo)\b""").containsMatchIn(low)
        val days =
            when {
                nextWeek -> today.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY)).let { it..it.plusDays(6) }
                tomorrowOnly -> today.plusDays(1)..today.plusDays(1)
                else -> NotGoing.days(text, today)
            }
        return NotGoing.classes(days, slots, changes).map { (_, unit, date) ->
            ScheduleChange(ScheduleChange.Kind.CANCELLED, unit, date, null, null, source.take(60), text.take(160), 0.6)
        }
    }

    /** The proposal a message carries, or null when it says nothing the timetable cares about. */
    fun detect(
        title: String,
        raw: String,
        slots: List<CachedSlot>,
        today: LocalDate,
        source: String = title,
        /** The conversation's lines just before this one, newest first: "it's cancelled" is about the class they named. */
        recent: List<String> = emptyList(),
    ): ScheduleChange? {
        val text = MessageText.normalize(raw)
        val low = text.lowercase(Locale.ROOT)
        // "No class tomorrow lol just kidding": taken back in the same breath.
        if (Regex("""\b(just kidding|jk|kidding|utani tu|natania)\b""").containsMatchIn(low)) return null
        val units = slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet()
        val parsed0 = CaptureParser.parse(text.replace(FROM_DAY, " "), today, units)
        // "Tomorrow's 7am has been pushed to 9am": the time before the move word names the class, the one after is its
        // new start (2026-10-12: read as nothing; a moved time was otherwise taken from whichever came first).
        val shift =
            MOVE.find(low)?.let { m ->
                val before = CaptureParser.parse(text.substring(0, m.range.first), today, units)
                val after = CaptureParser.parse(text.substring(m.range.last + 1).replace(FROM_DAY, " "), today, units)
                if (before?.time != null && after?.time != null && before.time != after.time) Triple(before.time, after.time, after.date ?: before.date) else null
            }
        val parsed = if (shift != null) parsed0?.copy(time = shift.second, date = shift.third ?: parsed0.date) else parsed0
        val named = unitIn(low, units) ?: unitIn(title.lowercase(Locale.ROOT), units)
        // Named nowhere in the message: his class at the time it names ("no 1pm class"), else
        // the unit the conversation was just about — read in context, and less sure for it.
        val classCue = CLASS_WORD.containsMatchIn(low) || ROOM_AFTER_CUE.containsMatchIn(low) || TEACHER.containsMatchIn(low) || shift != null
        val inferred =
            // "Note: Venue will be SGT 1" after a line about the class: the venue cue is enough to read it in context.
            if (named != null || !(CANCEL.containsMatchIn(low) || MOVE.containsMatchIn(low) || VENUE.containsMatchIn(low)) || !classCue) null
            else (if (shift != null) classAt(shift.first, shift.third, slots, today) else classAt(parsed?.time, parsed?.date, slots, today))
                // "The lecturer won't make it today": his only class that day.
                ?: (if (TEACHER.containsMatchIn(low) && CANCEL.containsMatchIn(low)) onlyClass(parsed?.date ?: today, slots) else null)
                ?: run {
                // Only the class word ties it to any earlier class talk; a bare "Venue will be SGT 1" is about the line
                // right before it (2026-10-08: it followed a career-talk poster, and became COSC 464's room).
                val context = if (CLASS_WORD.containsMatchIn(low)) recent else recent.take(1)
                context.firstNotNullOfOrNull { r -> unitIn(MessageText.normalize(r).lowercase(Locale.ROOT), units) }?.let { it to null }
            }
        val unit = named ?: inferred?.first ?: return null
        // A unit's group-work chat talks about its own meetings: "let's start at 11:20" and "for those not
        // in the meeting" are the group's, not the class's (2026-10-08, his COSC 434 GROUP WORK chat).
        // There a change is the class's only when the line says class, or names the unit itself.
        if (unitIn(low, units) == null && GROUP_CHAT.containsMatchIn(title.lowercase(Locale.ROOT)) && !CLASS_WORD.containsMatchIn(low) && !ASSESS.containsMatchIn(low)) return null
        val time = parsed?.time
        val venue = room(low, slots, units)
        var kind =
            when {
                EXTRA.containsMatchIn(low) && time != null -> ScheduleChange.Kind.EXTRA
                // A meeting invite that only says "test" in passing is the class itself, held online (see [INVITE]). A line
                // with no such word is left to the readers below and to MessageIntel's online-class reading, as before.
                INVITE.containsMatchIn(low) && ASSESS.containsMatchIn(low) && !ASSESS_SURE.containsMatchIn(low) && time != null -> ScheduleChange.Kind.MOVED
                ASSESS.containsMatchIn(low) && (time != null || parsed?.date != null) -> ScheduleChange.Kind.ASSESSMENT
                CANCEL.containsMatchIn(low) && !(MOVE.containsMatchIn(low) && time != null) -> ScheduleChange.Kind.CANCELLED
                MOVE.containsMatchIn(low) && time != null -> ScheduleChange.Kind.MOVED
                (VENUE.containsMatchIn(low) || ROOM_AFTER_CUE.containsMatchIn(low) || ROOM_FOR.containsMatchIn(low)) && venue != null -> ScheduleChange.Kind.VENUE
                CANCEL.containsMatchIn(low) -> ScheduleChange.Kind.CANCELLED
                // The class rep's bare line — "Cosc 451 tomorrow 7am", "Cosc 428 8am" — is the class at that time
                // (2026-10-08, missed eight times in a week): a move off the timetable's time, an extra on a day it has none.
                time != null && unitIn(low, units) != null && bare(low) -> ScheduleChange.Kind.MOVED
                // The rep's line with more after it: "COSC 428 Kesho 8am. Get ready to present your group project"
                // (2026-11-24, missed: the second sentence made it not bare). The first sentence is the announcement.
                time != null && unitIn(low, units) != null && bare(low.split(Regex("""[.!?\n]""")).first().trim()) -> ScheduleChange.Kind.MOVED
                // "Cosc 451 tomorrow we use this link from 7:30" (2026-11-13): the unit, a time, and the link to join by.
                time != null && unitIn(low, units) != null && LINK_CUE.containsMatchIn(low) -> ScheduleChange.Kind.MOVED
                // "We might have cosc 434 physically at 4pm, stay tuned" (2026-11-24, never read): the class at that time
                // today, a move when it meets today, an extra when it does not. "might" keeps it unconfirmed (Consequence).
                time != null && unitIn(low, units) != null && HAVE_CLASS.containsMatchIn(low) ->
                    if (slots.any { it.courseCode.equals(unitIn(low, units), ignoreCase = true) && it.weekday == (parsed?.date ?: today).dayOfWeek.value - 1 }) ScheduleChange.Kind.MOVED
                    else ScheduleChange.Kind.EXTRA
                else -> return null
            }
        val date = resolveDate(parsed?.date ?: inferred?.second, unit, slots, today, kind)
        // "Moved to Thursday 2pm" for a unit that does not meet on Thursdays is a class on a day
        // he has none — an extra one. As a move it bent nothing (there was no Thursday class to move).
        val onDay = slots.filter { it.courseCode.equals(unit, ignoreCase = true) && it.weekday == date.dayOfWeek.value - 1 }
        // Said bare at the class's own time, it changes nothing: that is "it's on" ([MessageReader.confirmation]).
        if (kind == ScheduleChange.Kind.MOVED && bare(low) && onDay.any { runCatching { LocalTime.parse(it.startTime) }.getOrNull() == time }) return null
        if (kind == ScheduleChange.Kind.MOVED && (parsed?.date != null || bare(low)) && onDay.isEmpty()) {
            kind = ScheduleChange.Kind.EXTRA
        }
        // A room and a start that is not the class's own ("lab 4 … from 7:20 am", 2026-09-25):
        // the class moved as well as changing rooms — the 7:20 was being dropped.
        if (kind == ScheduleChange.Kind.VENUE && time != null) {
            val usual = slots.filter { it.courseCode.equals(unit, ignoreCase = true) && it.weekday == date.dayOfWeek.value - 1 }.mapNotNull { runCatching { LocalTime.parse(it.startTime) }.getOrNull() }
            if (usual.isNotEmpty() && time !in usual) kind = ScheduleChange.Kind.MOVED
        }
        val confidence = if (unitIn(low, units) != null) 0.8 else 0.6
        return ScheduleChange(
            kind = kind,
            unit = unit,
            date = date,
            time = time,
            venue = venue,
            source = source.take(60),
            excerpt = sentence(text, low, unit),
            confidence = confidence,
        )
    }

    /**
     * His one class at [time] on the day the message means: the day it said, else today,
     * else tomorrow when today's has gone by. Null when no class, or more than one unit,
     * meets then.
     */
    private fun classAt(time: LocalTime?, said: LocalDate?, slots: List<CachedSlot>, today: LocalDate): Pair<String, LocalDate>? {
        time ?: return null
        for (day in listOfNotNull(said) .ifEmpty { listOf(today, today.plusDays(1)) }) {
            val hits = slots.filter { it.weekday == day.dayOfWeek.value - 1 && runCatching { LocalTime.parse(it.startTime) }.getOrNull() == time }.map { it.courseCode.uppercase(Locale.ROOT) }.distinct()
            if (hits.size == 1) return hits.single() to day
            if (hits.size > 1) return null
        }
        return null
    }

    /** His one class on [day], when there is exactly one: "the lecturer won't make it today" can mean nothing else. */
    private fun onlyClass(day: LocalDate, slots: List<CachedSlot>): Pair<String, LocalDate>? =
        slots.filter { it.weekday == day.dayOfWeek.value - 1 }.map { it.courseCode.uppercase(Locale.ROOT) }.distinct().singleOrNull()?.let { it to day }

    /**
     * The room a message names: one said after a cue ("venue will be SGT1", "in
     * LT2"), else one of the known buildings, else a room from his timetable
     * written without its space. Never a unit code or a clock time.
     */
    /** The room [text] names, by the same rules as a venue change; null when none. */
    fun roomIn(text: String, slots: List<CachedSlot>): String? = room(MessageText.normalize(text).lowercase(Locale.ROOT), slots, slots.map { it.courseCode.uppercase(Locale.ROOT) }.toSet())

    private fun room(low: String, slots: List<CachedSlot>, units: Set<String>): String? {
        val prefixes = units.map { it.substringBefore(' ').lowercase(Locale.ROOT) }.toSet()
        fun ok(raw: String): String? {
            val letters = raw.takeWhile { it.isLetter() }
            if (letters in prefixes) return null
            val tidy = raw.uppercase(Locale.ROOT).replace(Regex("""\s*-\s*|\s+"""), " ").trim()
            // His timetable's spelling when it is one of his rooms.
            return slots.mapNotNull { it.venue }.firstOrNull { it.replace(" ", "").equals(tidy.replace(" ", ""), ignoreCase = true) } ?: tidy
        }
        ROOM_AFTER_CUE.findAll(low).firstNotNullOfOrNull { ok(it.groupValues[1]) }?.let { return it }
        ROOM_AFTER_IN.findAll(low).firstNotNullOfOrNull { ok(it.groupValues[1]) }?.let { return it }
        ROOM_FOR.find(low)?.let { ok(it.groupValues[1]) }?.let { return it }
        ROOM.find(low)?.groupValues?.get(1)?.let { ok(it) }?.let { return it }
        val compact = low.replace(" ", "")
        return slots.mapNotNull { it.venue }.firstOrNull { v -> v.length >= 3 && compact.contains(v.replace(" ", "").lowercase(Locale.ROOT)) }
    }

    /** The unit of his a line names: "COSC 434", "cosc434", or a bare "434" when only one of his units ends so. */
    fun unitOf(text: String, units: Set<String>): String? = unitIn(text.lowercase(Locale.ROOT), units.map { it.uppercase(Locale.ROOT) }.toSet())

    /** A unit code the phone knows, written any of the ways people write it. */
    private fun unitIn(low: String, units: Set<String>): String? {
        for (m in UNIT.findAll(low)) {
            val code = "${m.groupValues[1].uppercase(Locale.ROOT)} ${m.groupValues[2]}"
            if (code in units) return code
        }
        for (m in BARE_UNIT.findAll(low)) {
            val hits = units.filter { it.endsWith(" " + m.groupValues[1]) }
            if (hits.size == 1) return hits.single()
        }
        return null
    }

    /**
     * The day the change is about: the one the message named, else the next
     * day that unit meets (today included) — a "no class" on a day with no
     * class is a message about the next one.
     */
    private fun resolveDate(said: LocalDate?, unit: String, slots: List<CachedSlot>, today: LocalDate, kind: ScheduleChange.Kind): LocalDate {
        if (said != null) return said
        if (kind == ScheduleChange.Kind.EXTRA || kind == ScheduleChange.Kind.ASSESSMENT) return today
        val days = slots.filter { it.courseCode.equals(unit, ignoreCase = true) }.map { DayOfWeek.of(it.weekday + 1) }.toSet()
        if (days.isEmpty()) return today
        var day = today
        repeat(7) {
            if (day.dayOfWeek in days) return day
            day = day.plusDays(1)
        }
        return today
    }

    /** The sentence that names the unit, trimmed. */
    private fun sentence(text: String, low: String, unit: String): String {
        val parts = text.split(Regex("""(?<=[.!?\n])\s+"""))
        val hit = parts.firstOrNull { it.lowercase(Locale.ROOT).contains(unit.lowercase(Locale.ROOT).replace(" ", "")) || it.lowercase(Locale.ROOT).contains(unit.lowercase(Locale.ROOT)) }
        return (hit ?: text).trim().take(160)
    }

    /**
     * The timetable plus the extra classes he accepted for the coming week, each
     * as a slot on its own weekday — so a message about an extra class finds the
     * day it means (2026-09-25: "venue will be SGT1" was about today's extra
     * COSC 472, whose regular day is Tuesday).
     */
    /** A stored word as the change it said; null for a row this build cannot read. */
    /**
     * An event's name as he should see it: the post's own ("Movie Night") when the row was filed under the
     * group's name ("Gamenights that are Kool", read before 2026-10-08), else as filed.
     */
    private val COUNTDOWN = Regex("""(?i)\b(?:\d+|one|two|three|four|five|six|seven|a)\s+(?:more\s+)?(?:days?|weeks?|sleeps?)\s+(?:to\s+go|left|remaining)\b|\bcount\s*down\b|\bdays?\s+to\s+go\b""")

    /** "ONE More DAY TO GO", "3 days left", "countdown": a poster counting down, never a timed thing on his day. */
    fun countdown(name: String): Boolean = COUNTDOWN.containsMatchIn(name)

    private val RANGE = Regex("""(?i)\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)?\s*(?:-|–|—|to)\s*(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)\b""")

    /** The end of a "8:30 AM - 4:30 PM" range that starts at [start], or null. */
    fun rangeEnd(text: String, start: LocalTime): LocalTime? =
        RANGE.findAll(text).firstNotNullOfOrNull { m ->
            fun h(v: String, mark: String) = v.toInt().let { x -> if (mark.equals("pm", true) && x < 12) x + 12 else if (mark.equals("am", true) && x == 12) 0 else x }
            val endMark = m.groupValues[6]
            val startMark = m.groupValues[3].ifEmpty { endMark }
            val s = runCatching { LocalTime.of(h(m.groupValues[1], startMark), m.groupValues[2].ifEmpty { "0" }.toInt()) }.getOrNull() ?: return@firstNotNullOfOrNull null
            val e = runCatching { LocalTime.of(h(m.groupValues[4], endMark), m.groupValues[5].ifEmpty { "0" }.toInt()) }.getOrNull() ?: return@firstNotNullOfOrNull null
            e.takeIf { s == start && it.isAfter(start) }
        }

    fun eventName(row: ScheduleChangeRow): String =
        if (Consequence.namedForChat(row)) MessageText.headline(row.excerpt) ?: row.unit else row.unit

    /** "Venue: SGT1, Science Complex" → "SGT1, Science Complex": the place, not its label. */
    fun eventVenue(venue: String): String = venue.replace(Regex("""(?i)^\s*(venue|platform|location|where|place)\s*[:\-]\s*"""), "").trim().ifBlank { venue }

    fun fromRow(row: ScheduleChangeRow): ScheduleChange? =
        runCatching {
            ScheduleChange(
                kind = ScheduleChange.Kind.valueOf(row.kind),
                unit = row.unit,
                date = LocalDate.parse(row.date),
                time = row.time?.let { LocalTime.parse(it) },
                venue = row.venue,
                source = row.source,
                excerpt = row.excerpt,
                confidence = row.confidence,
                end = row.endTime?.let { LocalTime.parse(it) },
            )
        }.getOrNull()

    fun withExtras(slots: List<CachedSlot>, accepted: List<ScheduleChangeRow>, today: LocalDate): List<CachedSlot> =
        slots + (0L..6L).flatMap { d -> apply(slots, today.plusDays(d), accepted).filter { it.id.startsWith("extra:") } }

    // --- applying what he accepted ----------------------------------------------------------

    /**
     * The timetable for [date] with the accepted changes applied: a
     * cancelled class is gone, a moved one starts when the message said, a
     * new venue replaces the room, an extra class is added. [resolve] less what is off.
     */
    fun apply(slots: List<CachedSlot>, date: LocalDate, accepted: List<ScheduleChangeRow>): List<CachedSlot> =
        resolve(slots, date, accepted).filterNot { it.cancelled }.map { it.slot }

    /**
     * The coming week ([today] and the six days after) with every day's accepted changes applied, not only today's
     * (2026-12-01: COSC 472 moved to Tue 10:30 on Monday, but tomorrow's wake was planned off its old 07:00 slot, so
     * Skye put him to bed at 22:15 and up at 05:45 for a class that was not then). Each date resolves its own weekday.
     */
    fun applyWeek(slots: List<CachedSlot>, today: LocalDate, accepted: List<ScheduleChangeRow>): List<CachedSlot> =
        (0L..6L).fold(slots) { acc, d -> apply(acc, today.plusDays(d), accepted) }

    /**
     * [date]'s classes and events as they stand (the canvas's `resolveDay`, roadmap M2): the timetable with what he
     * accepted, a cancelled one kept and marked so a screen can strike it through and offer Undo. The ring, TODAY, WEEK,
     * the alarms and the plan all read the day through this ([apply] is it, less what is off).
     */
    fun resolveDay(slots: List<CachedSlot>, date: LocalDate, accepted: List<ScheduleChangeRow>): List<ResolvedSlot> =
        resolve(slots, date, accepted).filter { it.slot.weekday == date.dayOfWeek.value - 1 }.sortedBy { it.slot.startTime }

    /** Every slot, [date]'s weekday resolved (the other weekdays as they are), in [apply]'s order. */
    private fun resolve(slots: List<CachedSlot>, date: LocalDate, accepted: List<ScheduleChangeRow>): List<ResolvedSlot> {
        val today = accepted.filter { it.status == ScheduleChangeRow.ACCEPTED && it.date == date.toString() }
        val weekday = date.dayOfWeek.value - 1
        if (today.isEmpty()) return slots.map { ResolvedSlot(it, if (it.weekday == weekday && ResolvedSlot.online(it.venue)) ResolvedSlot.Status.ONLINE else ResolvedSlot.Status.ON) }
        // The day's classes: the timetable's and the extra ones — a room or a time
        // said later applies to both (2026-09-25: "venue will be SGT1" could never
        // reach the extra 10:00 COSC 472 that a class list had added).
        val extras =
            today.filter { it.kind == ScheduleChange.Kind.EXTRA.name && it.time != null }.mapNotNull { c ->
                // No timetable row for the unit (2026-11-03: classes come from the group, not a fixed week): the
                // announcement alone is the class.
                val base = slots.firstOrNull { it.courseCode.equals(c.unit, ignoreCase = true) }
                    ?: CachedSlot("unit:${c.unit}", "", c.unit, c.unit, weekday, c.time!!, c.time, c.venue, java.time.ZoneId.systemDefault().id)
                val start = LocalTime.parse(c.time)
                val end = c.endTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() }?.takeIf { it.isAfter(start) } ?: start.plusHours(2)
                base.copy(id = "extra:${c.id}", weekday = weekday, startTime = start.toString(), endTime = end.toString(), venue = c.venue ?: base.venue)
            }
        val out = slots.filter { it.weekday != weekday }.map { ResolvedSlot(it, ResolvedSlot.Status.ON) }.toMutableList()
        for (slot in slots.filter { it.weekday == weekday } + extras) {
            // What was said after it: an extra class's own row is how it came to be, not a change to it.
            val changes = today.filter { it.unit.equals(slot.courseCode, ignoreCase = true) && "extra:${it.id}" != slot.id }
            changes.lastOrNull { it.kind == ScheduleChange.Kind.CANCELLED.name }?.let { c ->
                out += ResolvedSlot(slot, ResolvedSlot.Status.CANCELLED, c.id, c.source)
                continue
            }
            var s = slot
            var status = ResolvedSlot.Status.ON
            var by: ScheduleChangeRow? = null
            changes.lastOrNull { it.kind == ScheduleChange.Kind.MOVED.name && it.time != null }?.let { c ->
                val start = LocalTime.parse(c.time)
                val length = java.time.Duration.between(LocalTime.parse(slot.startTime), LocalTime.parse(slot.endTime))
                val end = c.endTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() }?.takeIf { it.isAfter(start) } ?: start.plus(length)
                s = s.copy(startTime = start.toString(), endTime = end.toString(), venue = c.venue ?: s.venue)
                status = ResolvedSlot.Status.MOVED
                by = c
            }
            changes.lastOrNull { it.kind == ScheduleChange.Kind.VENUE.name && it.venue != null }?.let { c ->
                s = s.copy(venue = c.venue)
                by = by ?: c
            }
            if (status == ResolvedSlot.Status.ON && ResolvedSlot.online(s.venue)) status = ResolvedSlot.Status.ONLINE
            out += ResolvedSlot(s, status, by?.id, by?.source)
        }
        // An event he added, WITH a real time: on the day's timeline — get ready, leave by — for
        // two hours. An event with no real hour (a club post that named a day but no time, parsed
        // to midnight) must NEVER become a 00:00 "commitment": that was Jarvis telling him to leave
        // at 23:39 for a GDG meeting at the engineering drawing room at midnight and pushing his
        // sleep past it (2026-09-30). No real time → not a timed commitment.
        // His word about an event reaches it as it reaches a class (2026-10-09: "Game" said off twice stayed on
        // the day): off takes it away, a new time moves it, a room changes it. And one event heard in two chats
        // of the same group, or twice in one, is one event (the family meeting was on the day twice).
        val events = mutableListOf<ResolvedSlot>()
        for (c in today.filter { it.kind == ScheduleChange.Kind.EVENT.name && it.time != null && it.time != "00:00" }.sortedBy { it.createdAt }) {
            val name = eventName(c)
            // A countdown is a poster, not an event (roadmap M2, 2026-10-22: "ONE More DAY TO GO" sat on Saturday at 04:00).
            if (countdown(name)) continue
            val about = today.filter { it.kind != ScheduleChange.Kind.EVENT.name && (it.unit.equals(name, ignoreCase = true) || it.unit.equals(c.unit, ignoreCase = true)) && it.createdAt >= c.createdAt }
            val off = about.lastOrNull { it.kind == ScheduleChange.Kind.CANCELLED.name }
            val moved = about.lastOrNull { it.kind == ScheduleChange.Kind.MOVED.name && it.time != null }
            val start = LocalTime.parse(moved?.time ?: c.time)
            val venue = (about.lastOrNull { it.kind == ScheduleChange.Kind.VENUE.name && it.venue != null }?.venue ?: moved?.venue ?: c.venue)?.let(::eventVenue)
            val group = c.source.substringBefore(" · ").trim()
            if (events.any { !it.cancelled && it.slot.startTime == start.toString() && it.slot.courseTitle.substringBefore(" · ").trim().equals(group, ignoreCase = true) }) continue
            val tz = slots.firstOrNull()?.tz ?: java.time.ZoneId.systemDefault().id
            // Its own end when it said one ("8:30 AM - 4:30 PM": the exhibition, 2026-12-03, ran to 09:30 and the gym was put at 15:00).
            val end = c.endTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() }?.takeIf { it.isAfter(start) } ?: rangeEnd(c.excerpt, start) ?: start.plusHours(1).let { if (it < start) LocalTime.of(23, 59) else it }
            val slot = CachedSlot(id = "event:${c.id}", courseId = "", courseCode = name, courseTitle = c.source, weekday = weekday, startTime = start.toString(), endTime = end.toString(), venue = venue, tz = tz)
            events +=
                when {
                    off != null -> ResolvedSlot(slot, ResolvedSlot.Status.CANCELLED, off.id, off.source)
                    moved != null -> ResolvedSlot(slot, ResolvedSlot.Status.MOVED, moved.id, moved.source)
                    else -> ResolvedSlot(slot, ResolvedSlot.Status.ON)
                }
        }
        return out + events
    }
}

/**
 * One class or event of a day as it stands (roadmap M2, the canvas's `ResolvedSlot`): the slot as it will happen, whether
 * it is on, off, moved or online, and the accepted change that made it so — its id is what Undo takes back, its source
 * says who said so ("You" for his own word, else the chat).
 */
data class ResolvedSlot(val slot: CachedSlot, val status: Status, val changeId: Long? = null, val source: String? = null) {
    enum class Status { ON, CANCELLED, MOVED, ONLINE }

    val cancelled: Boolean
        get() = status == Status.CANCELLED

    companion object {
        /** A room that is no room: the class happens on a screen ([Links.online]). */
        fun online(venue: String?): Boolean = Links.online(venue)
    }
}
