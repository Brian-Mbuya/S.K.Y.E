package com.jarvis.app.brain

import java.time.Duration
import java.time.ZonedDateTime
import java.util.Locale

/**
 * One real-world thing with a time on it: the row of the one ledger (design 2026-11-16, step 1 of 5).
 *
 * Today a thing can live in six places (reminders, tasks, coursework, schedule changes, the calendar, the routine),
 * each with its own rules for time, alarms and "done". This is the single shape they all become. In step 1 nothing
 * reads it: [Things] builds the rows in the shadow, merges what is the same thing, and lists where the old places
 * disagree. Pure Kotlin, so a bad day can be replayed in a test.
 */
data class Thing(
    /** Stable for the thing: "class:COSC 464:2026-11-17", "task:<id>", "calendar:<id>:<date>". */
    val id: String,
    val type: Type,
    val title: String,
    /** The course, when it has one: "COSC 464". */
    val unit: String? = null,
    val start: ZonedDateTime? = null,
    val end: ZonedDateTime? = null,
    /** By when it must be done; null when nothing is due. */
    val due: ZonedDateTime? = null,
    /** A named place, [ONLINE], or null for unknown. Unknown never gets a trip. */
    val place: String? = null,
    /** CONFIRMED, PREDICTED, UNCONFIRMED, COMPLETED or CANCELLED: the five he already has. */
    val status: String = "CONFIRMED",
    val source: Source = Source.SKYE,
    /** What was said, in a few words: "confirmed in the group", "you set it". */
    val evidence: String = "",
    /** When it rings. Two within [SAME_ALARM_MIN] of each other is one alarm set twice. */
    val alarms: List<ZonedDateTime> = emptyList(),
    /** Where Skye planned it today, for a thing with no time of its own. */
    val slot: ZonedDateTime? = null,
    /** The older row this is the new version of, so a moved class is one thing with a history. */
    val replaces: String? = null,
    /** The old places it was found in ("reminders", "coursework"), so a finding can name both. */
    val from: Set<String> = emptySet(),
    /** Nothing behind it can tick it off (an assessment with no task): Done would do nothing. */
    val noDone: Boolean = false,
    /** Its title stays on the phone (a calendar event): a finding names it by kind, never by title. */
    val private: Boolean = false,
) {
    enum class Type { CLASS, CAT, DEADLINE, MEETING, TASK, REMINDER, ERRAND, ROUTINE, FILM }

    /** Who said so, strongest first: when two rows are one thing, the stronger one's facts win. */
    enum class Source { YOU, MESSAGE, CALENDAR, SKYE }

    /** The moment it sits at on the day: its own time, else the slot Skye gave it, else when it is due. */
    val at: ZonedDateTime? get() = start ?: slot ?: due

    val open: Boolean get() = status != "COMPLETED" && status != "CANCELLED"

    /** How a finding names it. */
    val shown: String get() = if (private) "a calendar event" else title

    companion object {
        const val ONLINE = "ONLINE"
    }
}

object Things {
    /** Two rows that start this close together and are about one subject are one thing. */
    const val SAME_THING_MIN = 30L

    /** A reminder this long before a thing, naming it, is that thing's alarm and not a thing of its own. */
    const val ALARM_BEFORE_MIN = 120L

    /** Two rings this close together for one thing are one alarm set twice. */
    const val SAME_ALARM_MIN = 10L

    /** A meeting from a chat that ended this long ago and was never closed. */
    const val STALE_HOURS = 24L

    enum class Kind {
        /** One thing held in two places. */
        TWICE,

        /** One thing ringing twice. */
        TWO_ALARMS,

        /** One routine block at two times on one day. */
        TWO_TIMES,

        /** Nothing can tick it off. */
        NO_DONE,

        /** Over for a day and still open. */
        STALE,
    }

    data class Finding(val kind: Kind, val ids: List<String>, val line: String)

    /** The ledger as it would stand, and every place the old tables disagree about it. */
    data class Ledger(val things: List<Thing>, val findings: List<Finding>) {
        /** The same findings give the same text, so a check that found nothing new writes nothing new. */
        val signature: String get() = findings.map { it.kind.name + ":" + it.ids.sorted().joinToString(",") }.sorted().joinToString(";")
    }

    private val UNIT = Regex("""\b([A-Za-z]{3,4})\s?(\d{3})\b""")
    /** "Room 204" and "KES 500" are not courses. */
    private val NOT_A_UNIT = setOf("room", "hall", "lab", "kes", "ksh", "top", "rm", "bob", "sh")
    private val FILLER = setOf("the", "a", "an", "at", "in", "on", "for", "to", "of", "class", "lecture", "lesson", "session", "reminder", "today", "tomorrow", "online", "meeting")

    /** "cosc464 cat" → "COSC 464". */
    fun unitOf(title: String): String? =
        UNIT.findAll(title).firstOrNull { it.groupValues[1].lowercase(Locale.ROOT) !in NOT_A_UNIT }?.let { "${it.groupValues[1].uppercase(Locale.ROOT)} ${it.groupValues[2]}" }

    /**
     * What a title is about, with the time, the punctuation and the filler taken off: "COSC 464 — CAT 1 at 10:00" and
     * "cosc464 cat" are both "cosc464 cat". Two rows with one subject at one time are one thing.
     */
    fun subject(title: String): String {
        val t = title.lowercase(Locale.ROOT).replace(Regex("""\b\d{1,2}[:.]\d{2}\b"""), " ").replace(UNIT) { it.groupValues[1] + it.groupValues[2] }
        val words = t.split(Regex("""[^a-z0-9]+""")).filter { it.isNotBlank() && it !in FILLER && !it.all(Char::isDigit) }
        return words.joinToString(" ")
    }

    /** The two titles name one subject: equal, or one is the other with more said ("COSC 464" and "COSC 464 CAT"). */
    internal fun same(a: Thing, b: Thing): Boolean {
        val x = subject(a.title)
        val y = subject(b.title)
        if (x.isBlank() || y.isBlank()) return false
        if (x == y) return true
        val xs = x.split(" ").toSet()
        val ys = y.split(" ").toSet()
        // One inside the other only counts when a unit anchors it: "gym" is not "gym bag".
        return a.unit != null && a.unit == b.unit && (xs.containsAll(ys) || ys.containsAll(xs))
    }

    private fun near(a: ZonedDateTime?, b: ZonedDateTime?, minutes: Long): Boolean = a != null && b != null && Duration.between(a, b).abs().toMinutes() <= minutes

    /**
     * The rows from the six old places, made one ledger. Three rules, each one in this one place:
     *  1. a reminder naming a thing, shortly before it, is that thing's alarm;
     *  2. two rows about one subject at one time are one thing, and the stronger source's facts stand;
     *  3. anything left that the old places could not agree on is a [Finding].
     */
    fun ledger(rows: List<Thing>, now: ZonedDateTime): Ledger {
        val findings = mutableListOf<Finding>()
        val (reminders, rest) = rows.partition { it.type == Thing.Type.REMINDER }
        val things = rest.toMutableList()

        // 1. Reminders that are a thing's alarm.
        val loose = mutableListOf<Thing>()
        for (r in reminders) {
            val ring = r.start
            val i =
                if (ring == null) -1
                else things.indexOfFirst { t ->
                    val s = t.at
                    t.open && s != null && same(r, t) && !ring.isAfter(s) && Duration.between(ring, s).toMinutes() <= ALARM_BEFORE_MIN
                }
            if (i < 0 || ring == null) loose += r
            else things[i] = things[i].copy(alarms = things[i].alarms + ring + r.alarms, from = things[i].from + r.from)
        }
        // A reminder that is nobody's alarm is a thing of its own; it rings at its own time.
        things += loose.map { r -> if (r.start != null && r.alarms.isEmpty()) r.copy(alarms = listOf(r.start)) else r }

        // 2. One subject, one time, two places.
        val merged = mutableListOf<Thing>()
        for (t in things.sortedWith(compareBy<Thing> { it.source.ordinal }.thenBy { it.id })) {
            val i = merged.indexOfFirst { m -> m.id != t.id && sameThing(m, t) }
            if (i < 0) {
                merged += t
                continue
            }
            val m = merged[i]
            // One reminder set twice is a double ring (below), not two places.
            if (m.from != t.from) findings += Finding(Kind.TWICE, listOf(m.id, t.id), "${m.shown} is held twice: in ${places(m)} and in ${places(t)}.")
            merged[i] =
                m.copy(
                    unit = m.unit ?: t.unit, start = m.start ?: t.start, end = m.end ?: t.end, due = m.due ?: t.due, place = m.place ?: t.place,
                    alarms = m.alarms + t.alarms, slot = m.slot ?: t.slot, from = m.from + t.from, noDone = m.noDone && t.noDone,
                )
        }

        // 3. What is left to say about each thing.
        for (t in merged) {
            val rings = t.alarms.sorted()
            if (rings.zipWithNext().any { (a, b) -> near(a, b, SAME_ALARM_MIN) }) {
                findings += Finding(Kind.TWO_ALARMS, listOf(t.id), "${t.shown} rings twice within $SAME_ALARM_MIN minutes.")
            }
            if (t.noDone && t.open) findings += Finding(Kind.NO_DONE, listOf(t.id), "${t.shown} has nothing behind it to tick off.")
            val over = t.end ?: t.start?.plusHours(1)
            if (t.type == Thing.Type.MEETING && t.source == Thing.Source.MESSAGE && t.open && over != null && over.plusHours(STALE_HOURS).isBefore(now)) {
                findings += Finding(Kind.STALE, listOf(t.id), "${t.shown} ended over a day ago and is still open.")
            }
        }
        merged.filter { it.type == Thing.Type.ROUTINE && it.open && it.start != null }
            .groupBy { subject(it.title) to it.start!!.toLocalDate() }
            .values.filter { g -> g.size > 1 && g.zipWithNext().any { (a, b) -> !near(a.start, b.start, SAME_THING_MIN) } }
            .map { g -> g.sortedBy { it.start } }
            .forEach { g -> findings += Finding(Kind.TWO_TIMES, g.map { it.id }, "${g.first().shown} is at two times: ${g.joinToString(" and ") { clock(it.start!!) }}.") }

        return Ledger(merged.map { it.copy(alarms = it.alarms.distinct().sorted()) }.sortedBy { it.at?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE }, findings)
    }

    /** Two rows from different places that are one thing: one subject, and either one time or one due day. */
    private fun sameThing(a: Thing, b: Thing): Boolean {
        if (a.type == Thing.Type.ROUTINE || b.type == Thing.Type.ROUTINE) return false
        val x = a.at
        val y = b.at
        if (a.from.isNotEmpty() && a.from == b.from) {
            // In one place, only the same reminder set twice is one thing; two tasks called "Assignment" are two.
            return a.type == Thing.Type.REMINDER && b.type == Thing.Type.REMINDER && subject(a.title) == subject(b.title) && near(x, y, SAME_ALARM_MIN)
        }
        if (!same(a, b)) return false
        if (x == null && y == null) return true
        // A task with no time and a reminder with its name: the reminder is where its time was kept.
        if (x == null || y == null) return subject(a.title) == subject(b.title)
        val dated = a.start == null && a.slot == null || b.start == null && b.slot == null
        return if (dated) x.toLocalDate() == y.toLocalDate() else near(x, y, SAME_THING_MIN)
    }

    private fun places(t: Thing): String = t.from.sorted().joinToString(" and ").ifBlank { "the ledger" }

    private fun clock(t: ZonedDateTime): String = "%02d:%02d".format(t.hour, t.minute)
}
