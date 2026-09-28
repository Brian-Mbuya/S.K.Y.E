package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.WeeklyBlock
import java.time.Duration
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * His weekly blocks, checked against when he actually gets there (2026-09-28: "make it
 * adjustable based on my habits and data"). This uses a block with a place, and his
 * arrivals at that place on that day over the last six weeks. On four or more arrivals
 * that sit a quarter of an hour or more off the block's start, Jarvis proposes moving it,
 * with the evidence. It never moves a block by itself, and never on fewer samples.
 */
object WeeklyHabits {
    const val WEEKS = 6
    const val MIN_SAMPLES = 4
    const val DRIFT_MINUTES = 15L

    /** How early an arrival still counts as arriving for it. */
    private const val EARLY_MINUTES = 90L

    /** Minutes after the start he got to [b]'s place on each of the last [WEEKS] of its day. */
    fun arrivals(b: WeeklyBlock, places: List<EventRow>, now: ZonedDateTime): List<Long> {
        val place = b.place ?: return emptyList()
        val last = now.toLocalDate().with(TemporalAdjusters.previous(b.day))
        return (0 until WEEKS).mapNotNull { w ->
            val day: LocalDate = last.minusWeeks(w.toLong())
            val start = day.atTime(b.start).atZone(now.zone)
            val from = start.minusMinutes(EARLY_MINUTES).toInstant().toEpochMilli()
            val until = day.atTime(b.end).atZone(now.zone).toInstant().toEpochMilli()
            places.filter { it.type == EventType.PLACE_CHANGED && it.refId.equals(place, ignoreCase = true) && it.at in from..until }
                .minByOrNull { it.at }
                ?.let { Duration.between(start.toInstant(), java.time.Instant.ofEpochMilli(it.at)).toMinutes() }
        }
    }

    fun proposals(routine: Routine, places: List<EventRow>, now: ZonedDateTime): List<RhythmAnalytics.Proposal> {
        if (!routine.enabled) return emptyList()
        return routine.weekly.mapNotNull { b ->
            val seen = arrivals(b, places, now)
            if (seen.size < MIN_SAMPLES) return@mapNotNull null
            val median = seen.sorted()[seen.size / 2]
            if (kotlin.math.abs(median) < DRIFT_MINUTES) return@mapNotNull null
            val to = b.start.plusMinutes(median).let { it.withMinute(it.minute / 5 * 5) }
            val day = b.day.name.lowercase().replaceFirstChar { it.uppercase() }
            RhythmAnalytics.Proposal(
                setting = "weekly",
                value = "${b.name}:$to",
                title = "${b.name} at $to?",
                reason = "You got to ${b.place!!.lowercase().replace('_', ' ')} around $to the last ${seen.size} ${day}s, not ${b.start}. Jarvis would plan the day around when you really arrive.",
                samples = seen.size,
            )
        }
    }

    /** "Church:10:20" → the block moved to start then, as long as it was. */
    fun apply(routine: Routine, value: String): Routine {
        val name = value.substringBefore(':')
        val start = runCatching { java.time.LocalTime.parse(value.substringAfter(':')) }.getOrNull() ?: return routine
        return routine.copy(
            weekly = routine.weekly.map { b ->
                if (b.name != name) b else b.copy(start = start, end = start.plus(Duration.between(b.start, b.end)))
            },
        )
    }
}
