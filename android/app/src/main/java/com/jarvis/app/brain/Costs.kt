package com.jarvis.app.brain

import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * What his choices are costing him (2026-09-28: "show me the consequences of my actions,
 * not enough sleep, not going to class or the gym, not revising"). Each line is a measured
 * fact with what it rests on: the watch's nights, the class log, the gym and revision
 * verdicts, the phone's own screen time. It is shown when there is enough to say it, and it
 * is not shown on too little. It is never a lecture.
 */
object Costs {
    /** 0 fine, 1 worth a look, 2 costing him now. */
    data class Line(val key: String, val headline: String, val detail: String, val basis: String, val severity: Int)

    /** The usual advice for his age when he has not said his own: 7–9 hours; 8 is its middle. */
    const val ADVISED_SLEEP_HOURS = 8.0

    /** Nights a week's sleep is not judged on fewer than. */
    const val MIN_NIGHTS = 3

    /** Days of screen time "his usual" needs. */
    const val MIN_SCREEN_DAYS = 4

    /** Over his usual by this much, and the phone is worth a line. */
    const val SCREEN_OVER_MINUTES = 60

    data class Inputs(
        val now: ZonedDateTime,
        /** What he said he needs (Settings → Sleep → Hours); null → [ADVISED_SLEEP_HOURS], said as advice. */
        val sleepHours: Double?,
        /** Minutes asleep per night, this last week, as measured. */
        val nights: List<Pair<LocalDate, Int>>,
        /** Tonight's plan: in bed by, up at. */
        val bedtime: LocalTime?,
        val wake: LocalTime?,
        val week: WeekReview?,
        /** Attendance per unit this semester: unit → (attended, decided). */
        val attendance: Map<String, Pair<Int, Int>> = emptyMap(),
        /** Minutes on the phone today, and per earlier day. */
        val screenToday: Int? = null,
        val screenDays: List<Int> = emptyList(),
        val socialToday: Int? = null,
        /** The nearest test ahead: "COSC 451 CAT" and its day. */
        val nextTest: Pair<String, LocalDate>? = null,
    )

    fun hm(minutes: Int): String = if (minutes >= 60) "${minutes / 60} h" + (if (minutes % 60 >= 5) " ${minutes % 60} m" else "") else "$minutes m"

    /** "8 h tonight: in bed by 22:15 for 06:15" — the hours he should sleep, and what that asks of tonight. */
    fun sleepPlan(sleepHours: Double?, bedtime: LocalTime?, wake: LocalTime?): String? {
        val wanted = ((sleepHours ?: ADVISED_SLEEP_HOURS) * 60).toInt()
        val source = if (sleepHours == null) " (the usual advice: 7–9 h)" else ""
        wake ?: return "Sleep ${hm(wanted)} a night$source."
        val by = wake.minusMinutes(wanted.toLong())
        val planned = bedtime?.let { minutesBetween(it, wake) }
        val short = planned?.takeIf { it < wanted - 15 }?.let { " — your bedtime of $bedtime gives ${hm(it)}" } ?: ""
        return "Sleep ${hm(wanted)}$source: in bed by $by for $wake$short."
    }

    private fun minutesBetween(from: LocalTime, to: LocalTime): Int {
        val d = Duration.between(from, to).toMinutes().toInt()
        return if (d <= 0) d + 24 * 60 else d
    }

    fun lines(i: Inputs): List<Line> {
        val out = mutableListOf<Line>()
        val wanted = ((i.sleepHours ?: ADVISED_SLEEP_HOURS) * 60).toInt()

        // Sleep: the week's nights against what he needs.
        val nights = i.nights.filter { it.second > 60 }
        if (nights.size >= MIN_NIGHTS) {
            val avg = nights.sumOf { it.second } / nights.size
            val owed = nights.sumOf { maxOf(0, wanted - it.second) }
            val severity = when { owed >= 5 * 60 -> 2; owed >= 2 * 60 -> 1; else -> 0 }
            out +=
                Line(
                    "sleep",
                    if (owed > 30) "Short on sleep: ${hm(owed)} owed this week" else "Sleep on track",
                    "${hm(avg)} a night against ${hm(wanted)}" + (sleepPlan(i.sleepHours, i.bedtime, i.wake)?.let { ". $it" } ?: ""),
                    "${nights.size} nights, measured",
                    severity,
                )
        } else {
            sleepPlan(i.sleepHours, i.bedtime, i.wake)?.let { out += Line("sleep", "Tonight", it, if (i.sleepHours == null) "the usual advice" else "your routine", 0) }
        }

        // Classes: what was missed, and where each unit stands.
        i.week?.classes?.takeIf { it.decided > 0 }?.let { c ->
            val low = i.attendance.filter { (_, v) -> v.second >= 4 && v.first * 4 < v.second * 3 }
            val detail =
                buildList {
                    if (c.missedCodes.isNotEmpty()) add("missed ${c.missedCodes.joinToString(", ")}")
                    if (c.late > 0) add("late to ${c.late}")
                    low.forEach { (u, v) -> add("$u attendance ${v.first * 100 / v.second}% (${v.first} of ${v.second})") }
                }.joinToString("; ").ifBlank { "every class this week so far" }
            out += Line("classes", "Classes: ${c.attended} of ${c.decided} this week", detail.replaceFirstChar { it.uppercase() } + ".", "the class log", when { c.missed >= 2 || low.isNotEmpty() -> 2; c.missed == 1 -> 1; else -> 0 })
        }

        // Gym and revision: done against planned.
        i.week?.gym?.takeIf { it.of > 0 }?.let { g ->
            out += Line("gym", "Gym: ${g.done} of ${g.of} sessions this week", if (g.done < g.of) "A missed session carries to the next gym day." else "On plan.", "your ticks and the watch", if (g.done * 2 < g.of) 2 else if (g.done < g.of) 1 else 0)
        }
        i.week?.revision?.takeIf { it.of > 0 }?.let { r ->
            val test = i.nextTest?.let { (name, day) -> val d = Duration.between(i.now.toLocalDate().atStartOfDay(), day.atStartOfDay()).toDays(); " $name ${if (d == 0L) "today" else if (d == 1L) "tomorrow" else "in $d days"}." } ?: ""
            out += Line("revision", "Revision: ${r.done} of ${r.of} planned days", (if (r.done < r.of) "${r.of - r.done} planned sittings not seen." else "Every planned sitting seen.") + test, "study apps and the library", if (r.done * 2 < r.of && i.nextTest != null) 2 else if (r.done < r.of) 1 else 0)
        }

        // The phone: today against his own usual.
        val today = i.screenToday
        if (today != null && i.screenDays.size >= MIN_SCREEN_DAYS) {
            val usual = i.screenDays.sorted()[i.screenDays.size / 2]
            val over = today - usual
            if (over >= SCREEN_OVER_MINUTES) {
                val social = i.socialToday?.takeIf { it >= 30 }?.let { ", ${hm(it)} of it social" } ?: ""
                out += Line("phone", "Phone: ${hm(today)} today", "${hm(over)} over your usual ${hm(usual)}$social.", "${i.screenDays.size} days of screen time", if (over >= 2 * 60) 2 else 1)
            }
        }
        return out
    }
}
