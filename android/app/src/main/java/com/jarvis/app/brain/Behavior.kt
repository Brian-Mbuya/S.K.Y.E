package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.TravelRow
import com.jarvis.app.data.local.WorkoutRow
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A number Jarvis learned, and how much it rests on. */
data class Learned(val value: Int, val samples: Int)

/**
 * What the phone can learn from its own history without a model (§9):
 * medians and rates over the event store, the travel log and the workouts,
 * recent history weighted. Every figure says how many samples it rests on,
 * because a median of two is a guess with a straight face.
 *
 * Pure Kotlin so every figure can be checked on the JVM.
 */
object BehaviorAnalytics {
    private val json = Json { ignoreUnknownKeys = true }

    private fun field(row: EventRow, key: String): String? =
        row.context?.let { runCatching { (json.parseToJsonElement(it) as JsonObject)[key]?.jsonPrimitive?.content }.getOrNull() }

    /**
     * How long he actually takes to get out of the door: from the first
     * PREPARE seen for a class to the first TRAVELLING, per class, median.
     * Falls back to the default until three classes have been left for.
     */
    fun prepareMinutes(classStates: List<EventRow>): Int {
        val byClass = classStates.filter { it.refId != null }.groupBy { it.refId!! }
        val samples =
            byClass.values.mapNotNull { rows ->
                val prepare = rows.firstOrNull { field(it, "state") == ClassState.PREPARE.name }?.at ?: return@mapNotNull null
                val left = rows.firstOrNull { field(it, "state") == ClassState.TRAVELLING.name && it.at > prepare }?.at ?: return@mapNotNull null
                ((left - prepare) / 60_000L).toInt().takeIf { it in 1..120 }
            }
        if (samples.size < 3) return ScheduleEngine.DEFAULT_PREPARE_MINUTES
        return TravelTimeEstimator.median(samples).coerceIn(10, 45)
    }

    /** Of the reminders shown, the share answered (done or dismissed) rather than left to ring out or snoozed away. */
    fun reminderAnswerRate(events: List<EventRow>): Learned? {
        val shown = events.filter { it.type == EventType.REMINDER_SHOWN }.mapNotNull { it.refId }.toSet()
        if (shown.isEmpty()) return null
        val answered = events.filter { it.type == EventType.REMINDER_COMPLETED || it.type == EventType.REMINDER_DISMISSED }.mapNotNull { it.refId }.toSet()
        return Learned((answered.intersect(shown).size * 100 / shown.size), shown.size)
    }

    /** Of the tasks that reached an outcome, the share completed. */
    fun taskCompletionRate(events: List<EventRow>): Learned? {
        val done = events.count { it.type == EventType.TASK_COMPLETED }
        val failed = events.count { it.type == EventType.TASK_SKIPPED || it.type == EventType.TASK_MISSED }
        val total = done + failed
        if (total == 0) return null
        return Learned(done * 100 / total, total)
    }

    /** How long a session runs, first tick to last, median over the finished ones. */
    fun gymMinutes(workouts: List<WorkoutRow>): Learned? {
        val samples = workouts.mapNotNull { w -> if (w.startedAt != null && w.endedAt != null) ((w.endedAt - w.startedAt) / 60_000L).toInt().takeIf { it in 5..240 } else null }
        if (samples.isEmpty()) return null
        return Learned(TravelTimeEstimator.median(samples), samples.size)
    }

    /** Of the sessions started, the share where everything was done. */
    fun gymCompletionRate(workouts: List<WorkoutRow>): Learned? {
        val started = workouts.filter { it.startedAt != null }
        if (started.isEmpty()) return null
        val full = started.count { w -> w.completed.split(',').count { it.isNotBlank() } >= w.exerciseCount }
        return Learned(full * 100 / started.size, started.size)
    }

    /** When he usually sets off from [from] to [to] on [day]: the median minute of the day. */
    fun usualDeparture(travel: List<TravelRow>, from: String, to: String, day: DayOfWeek, zone: ZoneId): Learned? {
        val minutes =
            travel
                .filter { it.fromPlace == from && it.toPlace == to && it.dayOfWeek == day.value }
                .map { Instant.ofEpochMilli(it.departedAt).atZone(zone).toLocalTime().toSecondOfDay() / 60 }
        if (minutes.size < 2) return null
        return Learned(TravelTimeEstimator.median(minutes), minutes.size)
    }

    /**
     * How often a class was left for on time, late, or missed, from the outcomes on record.
     * Only class ids: before 2026-09-24 the gym block's and the brief's states were
     * also logged as [EventType.CLASS_STATE], and their "in_progress" / "missed" read
     * as classes.
     */
    fun classOutcomes(events: List<EventRow>): Map<String, Int> =
        events.filter { it.type == EventType.CLASS_STATE && it.outcome != null && it.refId?.startsWith("class:") == true }.groupingBy { it.outcome!! }.eachCount()

    /** A few lines for the settings sheet: what Jarvis has learned so far, and from how much. */
    fun summary(events: List<EventRow>, travel: List<TravelRow>, workouts: List<WorkoutRow>, zone: ZoneId): List<String> {
        val lines = mutableListOf<String>()
        val pairs = travel.groupBy { it.fromPlace to it.toPlace }
        for ((pair, rows) in pairs.entries.sortedByDescending { it.value.size }.take(4)) {
            val med = TravelTimeEstimator.median(rows.map { it.minutes })
            lines += "${pair.first.lowercase()} → ${pair.second.lowercase()}: about $med min (${rows.size} trip${if (rows.size == 1) "" else "s"})"
        }
        val prep = prepareMinutes(events.filter { it.type == EventType.CLASS_STATE })
        val prepSamples = events.filter { it.type == EventType.CLASS_STATE && field(it, "state") == ClassState.TRAVELLING.name }.mapNotNull { it.refId }.toSet().size
        lines += if (prepSamples >= 3) "Getting ready takes you about $prep min ($prepSamples classes)" else "Getting ready: assumed $prep min until three classes have been left for"
        reminderAnswerRate(events)?.let { lines += "Reminders answered: ${it.value}% of ${it.samples}" }
        taskCompletionRate(events)?.let { lines += "Tasks completed: ${it.value}% of ${it.samples}" }
        gymMinutes(workouts)?.let { lines += "A gym session runs about ${it.value} min (${it.samples})" }
        gymCompletionRate(workouts)?.let { lines += "Whole workout done: ${it.value}% of ${it.samples} sessions" }
        val outcomes = classOutcomes(events)
        if (outcomes.isNotEmpty()) lines += "Classes: " + outcomes.entries.joinToString(", ") { "${it.value} ${it.key}" }
        if (lines.isEmpty()) lines += "Nothing yet — a few days of use and this fills in."
        return lines
    }
}
