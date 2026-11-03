package com.jarvis.app.brain

import com.jarvis.app.sensors.SleepNight
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * BODY's night, honestly (2026-11-03). Brian, on Fri 30 Oct at four in the morning: "That sleep was yesterday night, and
 * yet again I didn't sleep tonight … I slept at 4am, and 'as usual', is that really the Baymax recommendations". The card
 * showed Thursday's 01:59 → 09:30 as LAST NIGHT, "As usual", because a night counted from the day before and late meant
 * only 02:00–06:59 against his own (late) usual.
 *
 * Last night is only the night that ended this morning ([SleepNight.date] is the morning he woke). Before it ends he is
 * "still up", and with no reading of it the card says so, never an older night in its place. A night is judged against a
 * healthy one, asleep by [TARGET_BED] and [TARGET_MINUTES] long, not against his own habit.
 */
object SleepCard {
    val TARGET_BED: LocalTime = LocalTime.of(23, 0)
    const val TARGET_MINUTES = 7 * 60

    /** A night is late once he is asleep this long past [TARGET_BED]. */
    private const val LATE_GRACE_MIN = 30L

    data class Card(
        /** The night shown on the bar, or null when there is none to show as last night. */
        val night: SleepNight?,
        val title: String,
        val verdict: String,
        /** One line under it: what the verdict means, or the newest night there is, named by its day. */
        val note: String,
        /** Minutes past [TARGET_BED] he fell asleep (0 when on time); null with no night. */
        val lateBy: Long?,
        val short: Boolean,
    )

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

    fun of(nights: List<SleepNight>, now: ZonedDateTime, awake: Boolean): Card {
        val today = now.toLocalDate()
        val night = nights.lastOrNull { it.date == today }
        val older = nights.lastOrNull { it.date.isBefore(today) }
        fun named(n: SleepNight) = "${n.date.minusDays(1).dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)} night: asleep ${n.bed.format(CLOCK)} → up ${n.wake.format(CLOCK)}, ${hm(n.minutes)}"
        if (night == null) {
            val t = now.toLocalTime()
            // Small hours, up, and nothing read for tonight: he has not slept yet.
            if (awake && t.isBefore(LocalTime.of(6, 0))) {
                val past = Duration.between(TARGET_BED, t).toMinutes().let { if (it < 0) it + 24 * 60 else it }
                return Card(null, "TONIGHT", "Still up at ${t.format(CLOCK)}", "No sleep yet — ${hm(past.toInt())} past ${TARGET_BED.format(CLOCK)}." + (older?.let { " Last: ${named(it)}." } ?: ""), null, false)
            }
            return Card(null, "LAST NIGHT", "No reading for last night yet", older?.let { "Newest: ${named(it)}." } ?: "", null, false)
        }
        val lateBy = lateBy(night.bed)
        val late = lateBy > LATE_GRACE_MIN
        val short = night.minutes < TARGET_MINUTES
        val verdict =
            when {
                late && short -> "Late and short"
                late -> "Late"
                short -> "Short"
                else -> "On time"
            }
        val note =
            buildList {
                if (late) add("asleep ${hm(lateBy.toInt())} after ${TARGET_BED.format(CLOCK)}")
                if (short) add("${hm(night.minutes)} of ${TARGET_MINUTES / 60} h")
            }.joinToString(" · ").replaceFirstChar { it.uppercase() }
        return Card(night, "LAST NIGHT", verdict, note, lateBy, short)
    }

    /** Minutes after [TARGET_BED] that [bed] is (a bed before noon is after midnight); 0 when before it. */
    fun lateBy(bed: LocalTime): Long {
        val m = Duration.between(TARGET_BED, bed).toMinutes()
        return when {
            bed.isBefore(LocalTime.NOON) -> m + 24 * 60
            m > 0 -> m
            else -> 0
        }
    }

    private fun hm(m: Int) = if (m >= 60) "${m / 60}h${"%02d".format(m % 60)}" else "${m} min"
}
