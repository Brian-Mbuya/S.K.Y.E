package com.jarvis.app.brain

import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.Workout
import java.time.LocalDate

/** One exercise on the day's list, with where he is on it. */
data class ExerciseLine(
    val index: Int,
    val name: String,
    /** "4 × 8", "3 × 12", "3 × 45 s". */
    val target: String,
    val done: Boolean,
    val skipped: Boolean,
    /** The one he is on: the first not yet done or skipped. */
    val current: Boolean,
)

/**
 * The day's workout as a session (§12): the exercises with their targets,
 * done / skipped / current, and the row that records it. The count of
 * exercises is metadata; the workout is the list.
 */
object GymSession {
    /** Sets × reps by the kind of movement, until the seed says otherwise. */
    fun target(exercise: String, override: String? = null): String {
        if (!override.isNullOrBlank()) return override
        val n = exercise.lowercase()
        return when {
            "plank" in n -> "3 × 45 s"
            "knee raise" in n || "leg raise" in n -> "3 × 12"
            listOf("bench", "squat", "deadlift", "leg press", "shoulder press", "pulldown", "pull-up", "row", "lunge").any { it in n } -> "4 × 8"
            else -> "3 × 12"
        }
    }

    fun lines(workout: Workout, done: Set<Int>, skipped: Set<Int>): List<ExerciseLine> {
        val current = workout.exercises.indices.firstOrNull { it !in done && it !in skipped }
        return workout.exercises.mapIndexed { i, name ->
            ExerciseLine(i, name, target(name, workout.targets[name]), done = i in done, skipped = i in skipped, current = i == current)
        }
    }

    fun finished(workout: Workout, done: Set<Int>, skipped: Set<Int>): Boolean = workout.exercises.indices.all { it in done || it in skipped }

    /** "3/6" — done over the list. */
    fun progress(workout: Workout, done: Set<Int>): String = "${done.size}/${workout.exercises.size}"

    /** The session row after a tick: started at the first, ended at the last. */
    fun record(existing: WorkoutRow?, date: LocalDate, workout: Workout, done: Set<Int>, skipped: Set<Int>, now: Long): WorkoutRow {
        val started = existing?.startedAt ?: now
        val ended = if (finished(workout, done, skipped)) (existing?.endedAt ?: now) else null
        return WorkoutRow(
            date = date.toString(),
            name = workout.name,
            exerciseCount = workout.exercises.size,
            completed = done.sorted().joinToString(","),
            skipped = skipped.sorted().joinToString(","),
            startedAt = started,
            endedAt = ended,
        )
    }

    fun csv(raw: String?): Set<Int> = raw?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.toSet() ?: emptySet()
}
