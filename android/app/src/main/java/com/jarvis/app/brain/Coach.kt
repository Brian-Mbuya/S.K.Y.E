package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.SleepNight
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * What Skye recommends, from his own data (2026-11-03). Brian: "is that really the Baymax recommendations we talked
 * about? shouldn't I be recommended to sleep early, go to the gym, eat better, more exercise … and finish the previous
 * stuff". A few clear lines, most pressing first, each with the fact behind it; nothing when the data says he is fine.
 *
 * Code picks what to say and every number in it; the morning brief's writer (the P4, else Gemma) only says it in its own
 * words, and [com.jarvis.app.ai.BriefCheck] refuses a rewrite that drops or invents a number.
 */
object Coach {
    const val MAX = 4

    /** Steps below this on a whole day is a sitting day. */
    const val LOW_STEPS = 5_000

    /** A sitting day's aim. */
    const val STEPS_AIM = 8_000

    data class Inputs(
        val now: ZonedDateTime,
        val nights: List<SleepNight>,
        val awake: Boolean,
        /** The days he went to the gym (ticked or seen there). */
        val gymDone: Set<LocalDate>,
        val gymDays: Set<DayOfWeek>,
        /** Today's plan as replanned: the gym block's time, breakfast, wind-down. */
        val today: List<RoutineItem>,
        /** Yesterday's steps, when a counter saw the day; null when nothing counted. */
        val stepsYesterday: Int?,
        /** Pending tasks from before today, with the day each was first seen. */
        val carried: List<Pair<String, LocalDate>>,
        /** When the plan has him up ([JarvisContext.wake]): the end of the night in progress. */
        val wake: java.time.LocalTime? = null,
    )

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    /** What a recommendation's button does in HOME's sheet (2026-11-04: a tap on the line must read it, not leave for Tasks). */
    enum class Action { ALARM, TASKS, TODAY }

    fun actionOf(tip: String): Action? =
        when {
            tip.startsWith("No sleep yet") || tip.startsWith("Still up") -> Action.ALARM
            tip.startsWith("Finish what's carried over") -> Action.TASKS
            tip.startsWith("No gym") -> Action.TODAY
            else -> null
        }

    fun tips(i: Inputs): List<String> = listOfNotNull(sleep(i), gym(i), social(i), steps(i), meals(i)).take(MAX)

    /**
     * Still up in the small hours (2026-11-03, Brian: "like its 5 and i have breakfast at 9, without any sleep"): when to
     * wake, from the plan's own wake (or a sleep block running now), rounded down to five minutes. Null when he is not
     * still up. On his phone at 03:12 the plan's day held only tonight's sleep block, so the wake had to come from the plan.
     */
    fun wakeAlarm(i: Inputs): ZonedDateTime? {
        val card = SleepCard.of(i.nights, i.now, i.awake)
        if (card.night != null || card.title != "TONIGHT") return null
        val at =
            i.today.firstOrNull { it.key == "sleep" && !it.start.isAfter(i.now.plusMinutes(5)) }?.end
                ?: i.wake?.let { i.now.toLocalDate().atTime(it).atZone(i.now.zone) }
                ?: return null
        return at.withMinute(at.minute - at.minute % 5).withSecond(0).withNano(0).takeIf { it.isAfter(i.now.plusMinutes(90)) }
    }

    /** Late last night (or still up): bed earlier tonight, with tonight's wind-down. */
    private fun sleep(i: Inputs): String? {
        val card = SleepCard.of(i.nights, i.now, i.awake)
        val windDown = i.today.firstOrNull { it.key == "wind_down" }?.start?.toLocalTime()?.takeIf { it.isBefore(SleepCard.TARGET_BED) } ?: SleepCard.TARGET_BED.minusMinutes(30)
        val target = SleepCard.TARGET_BED.format(CLOCK)
        // Still up: sleep now, till the plan's wake, and what that wake is for. No clock of "now" in it: the brief's facts
        // must not change by the minute.
        if (card.night == null && card.title == "TONIGHT") {
            val wake = wakeAlarm(i) ?: return "Still up past midnight: sleep now, and from tonight on be in bed by $target."
            val next = i.today.filter { it.key != "sleep" && it.start.isAfter(wake.minusMinutes(1)) }.minByOrNull { it.start }
            return "No sleep yet: sleep now until ${wake.format(CLOCK)}" + (next?.let { ", then ${it.title.substringBefore(" ·").substringBefore(" —").lowercase()} at ${it.start.format(CLOCK)}" } ?: "") +
                ". From tonight, in bed by $target."
        }
        val n = card.night ?: return null
        val late = (card.lateBy ?: 0) > 30
        if (!late && !card.short) return null
        val why = listOfNotNull(if (late) "asleep at ${n.bed.format(CLOCK)}" else null, if (card.short) "only ${n.minutes / 60}h${"%02d".format(n.minutes % 60)}" else null).joinToString(", ")
        return "Sleep earlier: last night you were $why. Wind down at ${windDown.format(CLOCK)} and be in bed by $target tonight."
    }

    /** Two or more of his gym days gone by without the gym: go today, at the plan's time. */
    private fun gym(i: Inputs): String? {
        if (i.gymDays.isEmpty()) return null
        val today = i.now.toLocalDate()
        if (today in i.gymDone) return null
        val last = i.gymDone.filter { it.isBefore(today) }.maxOrNull()
        val since = last ?: today.minusDays(14)
        val missed = (1L until ChronoUnit.DAYS.between(since, today)).map { since.plusDays(it) }.count { it.dayOfWeek in i.gymDays }
        if (missed < 2) return null
        val block = i.today.firstOrNull { it.key == "gym" || it.key.startsWith("pick:gym") }?.takeIf { it.start.isAfter(i.now) }
        val lastSaid = last?.let { "since ${it.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}" } ?: "in two weeks"
        return "No gym $lastSaid ($missed gym days missed): " + (block?.let { "go today at ${it.start.format(CLOCK)}." } ?: "fit in an hour today.")
    }

    /**
     * Work still open from before today. No longer a tip (2026-11-13, Brian on "GameDay (since Sat), See Maria (since
     * Sun)": "who cares about those stuff"): an old task is not news, and saying it daily is a nag. Kept for the day a
     * task has a real deadline to be late for.
     */
    private fun carried(i: Inputs): String? {
        val today = i.now.toLocalDate()
        val old = i.carried.filter { it.second.isBefore(today) }.sortedBy { it.second }
        if (old.isEmpty()) return null
        val named = old.take(2).joinToString(" and ") { (t, d) -> "${t.take(40)} (since ${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)})" }
        val more = if (old.size > 2) ", and ${old.size - 2} more" else ""
        return "Finish what's carried over: $named$more."
    }

    /**
     * A weekly block of his with people in it today (Rotaract on Wednesdays, a club): go. Time with people is part of a
     * healthy week, said once, with its time. Church is his own and needs no nudge.
     */
    private fun social(i: Inputs): String? {
        val b = i.today.firstOrNull { it.key.startsWith("weekly:") && !it.key.contains("church", ignoreCase = true) && it.start.isAfter(i.now) } ?: return null
        return "${b.title} at ${b.start.format(CLOCK)} ${if (b.start.hour >= 17) "tonight" else "today"}: go, time with people is part of a good week."
    }

    /** A sitting day yesterday: move more today. */
    private fun steps(i: Inputs): String? {
        val s = i.stepsYesterday ?: return null
        if (s >= LOW_STEPS) return null
        return "Move more: %,d steps yesterday. Aim for %,d today, a 30-minute walk does most of it.".format(Locale.ENGLISH, s, STEPS_AIM)
    }

    /** After a late or short night: a real breakfast at its time, and supper, not snacks. */
    private fun meals(i: Inputs): String? {
        val card = SleepCard.of(i.nights, i.now, i.awake)
        if (card.night == null || ((card.lateBy ?: 0) <= 30 && !card.short)) return null
        val breakfast = i.today.firstOrNull { it.key == "breakfast" }?.start?.toLocalTime()
        val supper = i.today.firstOrNull { it.key == "supper" }?.start?.toLocalTime()
        if (breakfast == null && supper == null) return null
        val at = listOfNotNull(breakfast?.takeIf { it.isAfter(i.now.toLocalTime()) }?.let { "breakfast at ${it.format(CLOCK)}" }, supper?.takeIf { it.isAfter(i.now.toLocalTime()) }?.let { "supper at ${it.format(CLOCK)}" })
        if (at.isEmpty()) return null
        return "Eat properly: ${at.joinToString(" and ")}, a real meal, not snacks."
    }
}
