package com.jarvis.app.brain

import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime

/** The pure parts of tomorrow's preview ([DayTick.tomorrow]), tested in [TomorrowPlanTest]. */
object TomorrowPlan {
    /** Words that say work is handed in at a class: a presentation, a submission, a CAT or test. */
    val DELIVER = Regex("""\b(present(?:ation|ing)?|project|submi(?:t|ssion)|cat|test|exam|demo)\b""")

    /**
     * Units whose class tomorrow was moved or added and whose work is handed in there: the change's words say so, or a
     * task of that unit does ("COSC 428 — group presentation" beside "COSC 428 Kesho 8am").
     */
    fun delivered(changes: List<ScheduleChangeRow>, taskTitles: List<String>, day: LocalDate): Set<String> =
        changes.filter {
            it.date == day.toString() && it.status == ScheduleChangeRow.ACCEPTED &&
                (it.kind == ScheduleChange.Kind.MOVED.name || it.kind == ScheduleChange.Kind.EXTRA.name)
        }.filter { c ->
            DELIVER.containsMatchIn(c.excerpt.lowercase()) || taskTitles.any { it.startsWith(c.unit, ignoreCase = true) && DELIVER.containsMatchIn(it.lowercase()) }
        }.map { it.unit.uppercase() }.toSet()

    /** Each delivered unit and when its class starts, for classes from [from] to [to] (accepted moves and extras). */
    fun deliveries(changes: List<ScheduleChangeRow>, taskTitles: List<String>, from: LocalDate, to: LocalDate, zone: java.time.ZoneId): Map<String, ZonedDateTime> {
        val out = mutableMapOf<String, ZonedDateTime>()
        var d = from
        while (!d.isAfter(to)) {
            val day = d
            for (u in delivered(changes, taskTitles, day)) {
                val c = changes.firstOrNull { it.unit.equals(u, ignoreCase = true) && it.date == day.toString() && it.time != null } ?: continue
                val at = runCatching { day.atTime(java.time.LocalTime.parse(c.time)).atZone(zone) }.getOrNull() ?: continue
                out.putIfAbsent(u, at)
            }
            d = d.plusDays(1)
        }
        return out
    }

    /**
     * The gym and some time out in the gaps the plan left (2026-11-24: "where's gym, sleep, revise, leisure"): the gym, an
     * hour in the first gap of 75 minutes or more from 15:00 to 20:00; time out, an hour and a half in the first such gap
     * from 18:00. Never over anything already there. Pure.
     */
    fun fill(entries: List<DayPlan.Entry>, from: ZonedDateTime, end: ZonedDateTime): List<DayPlan.Entry> {
        val out = entries.toMutableList()
        fun gap(after: ZonedDateTime, latestStart: ZonedDateTime, minutes: Long): ZonedDateTime? {
            val busy = out.map { it.start to it.end }.sortedBy { it.first }
            var t = maxOf(after, from)
            for ((s, e) in busy + (end to end)) {
                if (!t.isBefore(latestStart)) return null
                if (Duration.between(t, s).toMinutes() >= minutes + 15) return t.plusMinutes(15 - t.minute % 15L).let { if (t.minute % 15 == 0) t else it }
                if (e.isAfter(t)) t = e
            }
            return null
        }
        val day = from.toLocalDate()
        if (out.none { it.title.contains("gym", ignoreCase = true) }) {
            gap(day.atTime(15, 0).atZone(from.zone), day.atTime(20, 0).atZone(from.zone), 60)?.let { s ->
                out += DayPlan.Entry(id = "plan:gym:$day", kind = DayPlan.Kind.ROUTINE, title = "Gym", start = s, end = s.plusMinutes(60), place = "GYM", why = "free after class", placed = true, alarm = true)
            }
        }
        gap(day.atTime(18, 0).atZone(from.zone), end.minusMinutes(90), 90)?.let { s ->
            out += DayPlan.Entry(id = "plan:out:$day", kind = DayPlan.Kind.ROUTINE, title = "Time out · a film or a walk", start = s, end = s.plusMinutes(90), why = "the evening is free", placed = true)
        }
        return out.sortedBy { it.start }
    }
}
