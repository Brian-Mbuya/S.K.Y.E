package com.jarvis.app.brain

import android.content.Context
import com.jarvis.app.ui.Commitment
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The consequence pass (2026-11-12, Brian: "useful without me even knowing … just like Jarvis"): his next three days
 * laid side by side and compared two at a time. Until now every surface listed what he had on; none said when two of
 * them could not both happen. The case that asked for it was on his phone that morning: a full day in Nairobi until
 * 18:00, a night out in Chuka from 18:00, and a CAT the next day, shown as three rows and no word.
 *
 * Plain rules over [Commitment]s, no model: two fixed things at once ([Kind.OVERLAP]); one ending as the next starts
 * somewhere else ([Kind.TIGHT]); a deadline whose eve is already full ([Kind.PREP]). Only classes and events are
 * "fixed": a meal, the gym or a reminder moves, so it never collides. At most one is said ([worst]): HOME is not a
 * list of worries. It is a card with no push; it changes no alarm, no plan and no class state.
 */
object Collisions {
    /** How far ahead is compared: far enough to act on, near enough to be true. */
    const val HORIZON_HOURS = 72L

    /** Two things share at least this long before it is an overlap (a class running five minutes over is not one). */
    const val OVERLAP_MINUTES = 15L

    /** Less than this between two places is no time to get there. */
    const val TIGHT_MINUTES = 15L

    /** A day with this much fixed on it has no room to revise in. */
    const val FULL_DAY_MINUTES = 6 * 60L

    enum class Kind { OVERLAP, TIGHT, PREP }

    data class Collision(
        /** Stable for the same pair on the same day, so "Noted" holds while nothing changes. */
        val id: String,
        val kind: Kind,
        /** What is at stake: 3 a class or a deadline, 2 two events. */
        val weight: Int,
        /** When it bites: the later start, or the deadline. */
        val at: ZonedDateTime,
        val title: String,
        val detail: String,
        /** An overlap's two sides, to pick one on Home (v3 H4): titles and the commitments' keys. */
        val aTitle: String = "",
        val bTitle: String = "",
        val aKey: String = "",
        val bKey: String = "",
    )

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val ONLINE = Regex("""\b(online|zoom|meet|teams|virtual)\b|https?://""", RegexOption.IGNORE_CASE)
    private val WORD = Regex("""[\p{L}\p{N}]{3,}""")

    /** A building code before a room number: "BSL 003", "BSL001", "SRP L502". */
    private val BUILDING = Regex("""\b([A-Za-z]{2,4})\s?[A-Za-z]?\d{2,4}\b""")

    /** Fixed in time and place: a class or an event with hours. Routine blocks, reminders and all-day events are not. */
    private fun fixed(c: Commitment): Boolean =
        (c.kind == Commitment.Kind.CLASS || c.kind == Commitment.Kind.EVENT) && !c.allDay && c.end != null && c.end.isAfter(c.start)

    private fun words(s: String): Set<String> = WORD.findAll(s.lowercase(Locale.ROOT)).map { it.value }.toSet()

    /** One thing heard twice (a session posted in two groups) is not a clash with itself. */
    internal fun sameThing(a: Commitment, b: Commitment): Boolean {
        if (Duration.between(a.start, b.start).abs().toMinutes() > 5) return false
        // The same start in the same building is one thing told twice (2026-12-03: the exhibition in his calendar at
        // BSL001 and the poster's "BSL 003" were "Two events clash, pick one").
        val ba = a.venue?.let { BUILDING.find(it)?.groupValues?.get(1)?.uppercase(Locale.ROOT) }
        val bb = b.venue?.let { BUILDING.find(it)?.groupValues?.get(1)?.uppercase(Locale.ROOT) }
        if (ba != null && ba == bb) return true
        val wa = words(a.title)
        val wb = words(b.title)
        if (wa.isEmpty() || wb.isEmpty()) return false
        return wa.intersect(wb).size * 2 >= minOf(wa.size, wb.size)
    }

    private fun place(c: Commitment): String? = c.venue?.trim()?.takeIf { it.isNotEmpty() && !ONLINE.containsMatchIn(it) }

    private fun online(c: Commitment): Boolean = c.venue?.let { ONLINE.containsMatchIn(it) } == true

    private fun span(c: Commitment): String = "${c.title} ${c.start.format(CLOCK)}–${c.end!!.format(CLOCK)}"

    private fun key(vararg parts: String): String = parts.joinToString("|").hashCode().toUInt().toString(16)

    /** Every collision in the next [HORIZON_HOURS], the one that matters most first. */
    fun find(commitments: List<Commitment>, now: ZonedDateTime): List<Collision> {
        val until = now.plusHours(HORIZON_HOURS)
        val fixed = commitments.filter { fixed(it) && it.end!!.isAfter(now) && it.start.isBefore(until) }.sortedBy { it.start }
        val out = mutableListOf<Collision>()
        for (i in fixed.indices) {
            for (j in i + 1 until fixed.size) {
                val a = fixed[i]
                val b = fixed[j]
                if (sameThing(a, b)) continue
                val gap = Duration.between(a.end!!, b.start).toMinutes()
                if (gap >= TIGHT_MINUTES) continue
                val shared = Duration.between(maxOf(a.start, b.start), minOf(a.end!!, b.end!!)).toMinutes()
                val stake = if (a.kind == Commitment.Kind.CLASS || b.kind == Commitment.Kind.CLASS) 3 else 2
                if (shared >= OVERLAP_MINUTES) {
                    out +=
                        Collision(
                            "collide:overlap:" + key(a.title, b.title, b.start.toLocalDate().toString()), Kind.OVERLAP, stake, b.start,
                            // The prototype's words (v3 Main): "Two events clash at 19:00"; the two names are its choices.
                            if (b.start.toLocalDate() == now.toLocalDate()) "Two events clash at ${b.start.format(CLOCK)}" else "Two events clash ${b.start.format(DAY)} ${b.start.format(CLOCK)}",
                            "${b.start.format(DAY)}: ${span(a)}, ${span(b)}. You can't be at both.",
                            aTitle = a.title, bTitle = b.title, aKey = a.key.orEmpty(), bKey = b.key.orEmpty(),
                        )
                } else if (gap >= 0 && !online(a) && !online(b)) {
                    val from = place(a)
                    val to = place(b)
                    // Two rooms named and different, or one named place and nothing said of the other: no time between.
                    val apart = if (from != null && to != null) !from.equals(to, ignoreCase = true) else (from != null && a.kind == Commitment.Kind.EVENT) || (to != null && b.kind == Commitment.Kind.EVENT)
                    if (apart) {
                        out +=
                            Collision(
                                "collide:tight:" + key(a.title, b.title, b.start.toLocalDate().toString()), Kind.TIGHT, 2, b.start,
                                "No time between ${a.title} and ${b.title}",
                                "${b.start.format(DAY)}: ${a.title} ends ${a.end!!.format(CLOCK)}" + (from?.let { " at $it" } ?: "") +
                                    "; ${b.title} starts ${b.start.format(CLOCK)}" + (to?.let { " at $it" } ?: "") + ".",
                            )
                    }
                }
            }
        }
        out += prep(commitments, now, until)
        return out.sortedWith(compareByDescending<Collision> { it.weight }.thenBy { it.at })
    }

    /** The one worth saying, less what he has already noted. */
    fun worst(commitments: List<Commitment>, now: ZonedDateTime, noted: Set<String> = emptySet()): Collision? =
        find(commitments, now).firstOrNull { it.id !in noted }

    /** Minutes fixed on [day] between 06:00 and midnight. */
    internal fun booked(commitments: List<Commitment>, day: LocalDate): Pair<Long, List<Commitment>> {
        val zone = commitments.firstOrNull()?.start?.zone ?: return 0L to emptyList()
        val from = day.atTime(LocalTime.of(6, 0)).atZone(zone)
        val to = day.plusDays(1).atStartOfDay(zone)
        val on = commitments.filter { fixed(it) && it.start.isBefore(to) && it.end!!.isAfter(from) }.sortedBy { it.start }
        // Overlapping things do not book the same hour twice.
        var minutes = 0L
        var covered = from
        for (c in on) {
            val s = maxOf(c.start, covered)
            val e = minOf(c.end!!, to)
            if (e.isAfter(s)) {
                minutes += Duration.between(s, e).toMinutes()
                covered = e
            }
        }
        return minutes to on
    }

    /** A deadline whose eve is full: the day to prepare is an earlier one, and that is worth knowing before it is gone. */
    private fun prep(commitments: List<Commitment>, now: ZonedDateTime, until: ZonedDateTime): List<Collision> {
        val today = now.toLocalDate()
        return commitments
            .filter { it.kind == Commitment.Kind.DEADLINE && it.key?.startsWith("fuliza:") != true && it.start.isAfter(now) && it.start.isBefore(until.plusHours(24)) }
            .mapNotNull { d ->
                val eve = d.start.toLocalDate().minusDays(1)
                if (!eve.isAfter(today)) return@mapNotNull null
                val (minutes, on) = booked(commitments, eve)
                if (minutes < FULL_DAY_MINUTES) return@mapNotNull null
                val free = generateSequence(today) { it.plusDays(1) }.takeWhile { it.isBefore(eve) }.filter { booked(commitments, it).first < FULL_DAY_MINUTES }.toList()
                val before =
                    when {
                        free.isEmpty() -> "There is no open day before it."
                        free.size == 1 -> "${if (free[0] == today) "Today" else free[0].format(WEEKDAY)} is the day to prepare."
                        else -> free.joinToString(" and ") { if (it == today) "today" else it.format(WEEKDAY) }.replaceFirstChar { it.uppercase() } + " are the days to prepare."
                    }
                Collision(
                    "collide:prep:" + key(d.title, d.start.toLocalDate().toString(), on.joinToString { it.title }), Kind.PREP, 3, d.start,
                    "${d.title}: the day before is full",
                    "${eve.format(DAY)} has ${minutes / 60} h booked (${on.take(2).joinToString(", ") { span(it) }}). $before",
                )
            }
    }
}

/** Which collisions he has answered "Noted" to: kept by id, so a changed day asks again. */
object CollisionsNoted {
    private const val PREFS = "jarvis_collisions"
    private const val KEY = "noted"
    private const val KEEP = 40

    fun ids(context: Context): Set<String> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())

    fun note(context: Context, id: String) {
        runCatching {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val kept = (p.getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() && it != id } + id).takeLast(KEEP)
            p.edit().putString(KEY, kept.joinToString("\n")).apply()
        }
    }
}
