package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Optional personal routine configuration.
 *
 * Jarvis ships with no assumed lifestyle routine. A routine becomes active
 * only after explicit user/server input.
 */
/** One configured workout session. */
data class Workout(val name: String, val exercises: List<String>, val targets: Map<String, String> = emptyMap())

data class Routine(
    val enabled: Boolean = false,
    val gymDays: Set<DayOfWeek> = emptySet(),
    val gymSplit: Map<DayOfWeek, Workout> = emptyMap(),
    val gymStart: LocalTime? = null,
    val gymMinutes: Int? = null,
    val wakeTarget: LocalTime? = null,
    val breakfastAfterWakeMinutes: Int? = null,
    val supperPrep: LocalTime? = null,
    val revisionMinutes: Int? = null,
    val windDown: LocalTime? = null,
    val bedtimeLatest: LocalTime? = null,
    val sleepHours: Double? = null,
    val places: Map<String, String> = emptyMap(),
) {
    companion object {
        /** Parse only values explicitly supplied by the owner. */
        fun fromJson(raw: String): Routine {
            val json = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return Routine()
            val base = Routine()
            fun obj(parent: JsonObject?, key: String): JsonObject? = parent?.get(key) as? JsonObject
            fun str(parent: JsonObject?, key: String): String? = (parent?.get(key) as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            fun arr(parent: JsonObject?, key: String): JsonArray? = parent?.get(key) as? JsonArray
            val gym = obj(json, "gym")
            val days =
                arr(gym, "days")?.mapNotNull { DAY_CODES[it.jsonPrimitive.content.uppercase().take(3)] }?.toSet()?.takeIf { it.isNotEmpty() } ?: base.gymDays
            val workouts =
                obj(gym, "workouts")?.mapNotNull { (key, value) ->
                    val w = value as? JsonObject ?: return@mapNotNull null
                    val name = str(w, "name") ?: key
                    // An exercise is a string, or an object with sets and reps.
                    val entries = arr(w, "exercises") ?: JsonArray(emptyList())
                    val exercises = mutableListOf<String>()
                    val targets = mutableMapOf<String, String>()
                    for (e in entries) {
                        when (e) {
                            is JsonPrimitive -> exercises += e.content
                            is JsonObject -> {
                                val n = str(e, "name") ?: continue
                                exercises += n
                                val sets = (e["sets"] as? JsonPrimitive)?.content
                                val reps = (e["reps"] as? JsonPrimitive)?.content
                                if (sets != null && reps != null) targets[n] = "$sets × $reps"
                            }
                            else -> Unit
                        }
                    }
                    key to Workout(name, exercises, targets)
                }?.toMap() ?: emptyMap()
            val split =
                obj(gym, "split")?.mapNotNull { (day, value) ->
                    val code = DAY_CODES[day.uppercase().take(3)] ?: return@mapNotNull null
                    val id = (value as? JsonPrimitive)?.content ?: return@mapNotNull null
                    val workout = workouts[id] ?: return@mapNotNull null
                    code to workout
                }?.toMap()?.takeIf { it.isNotEmpty() } ?: base.gymSplit
            val morning = obj(json, "morning")
            val night = obj(json, "night")
            val meals = obj(json, "meals")
            val revision = obj(json, "revision")
            val rules = obj(json, "location_rules")
            return Routine(
                enabled = true,
                gymDays = days,
                gymSplit = split,
                wakeTarget = str(morning, "wake_target")?.let { clock(it) },
                breakfastAfterWakeMinutes = str(obj(meals, "breakfast"), "after_wake_minutes")?.toIntOrNull(),
                supperPrep = str(obj(meals, "supper"), "prep_start")?.let { clock(it) },
                windDown = str(night, "wind_down_start")?.let { clock(it) },
                bedtimeLatest = str(night, "bedtime")?.let { clock(it) },
                revisionMinutes = if (revision != null) str(revision, "minutes")?.toIntOrNull() ?: 120 else null,
                sleepHours = str(night, "sleep_hours")?.toDoubleOrNull(),
                places =
                    base.places +
                        listOfNotNull(
                            str(rules, "gym")?.let { "gym" to it },
                            str(rules, "breakfast")?.let { "breakfast" to it },
                            str(rules, "supper")?.let { "supper" to it },
                            str(rules, "sleep")?.let { "sleep" to it },
                            arr(rules, "revision")?.firstOrNull()?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }?.let { "revision" to it },
                        ),
            )
        }

        private val DAY_CODES =
            mapOf(
                "MON" to DayOfWeek.MONDAY, "TUE" to DayOfWeek.TUESDAY, "WED" to DayOfWeek.WEDNESDAY, "THU" to DayOfWeek.THURSDAY,
                "FRI" to DayOfWeek.FRIDAY, "SAT" to DayOfWeek.SATURDAY, "SUN" to DayOfWeek.SUNDAY,
            )

        private fun clock(value: String): LocalTime? = runCatching { LocalTime.parse(value.trim().take(5)) }.getOrNull()
    }
}

/** One thing the routine puts in the day. The gym item carries the day's exercises, in order. */
data class RoutineItem(
    val key: String,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime?,
    val place: String?,
    val note: String? = null,
    val exercises: List<String> = emptyList(),
)

object RoutinePlanner {
    private data class Busy(val start: LocalTime, val end: LocalTime, val code: String)

    private fun classes(slots: List<CachedSlot>, day: LocalDate, zone: ZoneId): List<Busy> =
        slots
            .filter { it.weekday == day.dayOfWeek.value - 1 }
            .mapNotNull { s ->
                val start = runCatching { LocalTime.parse(s.startTime) }.getOrNull() ?: return@mapNotNull null
                val end = runCatching { LocalTime.parse(s.endTime) }.getOrNull() ?: start.plusHours(1)
                Busy(start, end, s.courseCode)
            }
            .sortedBy { it.start }

    /** When he needs to be up: the wake target, or earlier for a 07:00 class or the gym. */
    fun wakeTime(routine: Routine, slots: List<CachedSlot>, day: LocalDate, zone: ZoneId): LocalTime? {
        if (!routine.enabled) return null
        val baseWake = routine.wakeTarget ?: return null
        val first = classes(slots, day, zone).firstOrNull()?.start
        var wake = baseWake
        if (first != null && first.minusMinutes(75) < wake) wake = first.minusMinutes(75)
        val gymStart = routine.gymStart
        if (gymStart != null && day.dayOfWeek in routine.gymDays && gymWindow(routine, slots, day, zone)?.first == gymStart) {
            wake = minOf(wake, gymStart.minusMinutes(20))
        }
        return maxOf(wake, LocalTime.of(5, 0))
    }

    /** The gym window: the early one unless a class makes it impractical, then after that class, else none. */
    fun gymWindow(routine: Routine, slots: List<CachedSlot>, day: LocalDate, zone: ZoneId): Pair<LocalTime, LocalTime>? {
        if (!routine.enabled || day.dayOfWeek !in routine.gymDays) return null
        val start = routine.gymStart ?: return null
        val minutes = routine.gymMinutes ?: return null
        val early = start to start.plusMinutes(minutes.toLong())
        val busy = classes(slots, day, zone)
        val first = busy.firstOrNull() ?: return early
        // Early gym needs the first class to start at least 90 minutes after it ends.
        if (first.start >= early.second.plusMinutes(90)) return early
        // Otherwise after that class, if the next one leaves room.
        val after = first.end.plusMinutes(15)
        val end = after.plusMinutes(minutes.toLong())
        val next = busy.getOrNull(1)
        if ((next == null || next.start >= end.plusMinutes(30)) && end <= LocalTime.of(12, 0)) return after to end
        return null
    }

    /** The longest free window between 09:00 and 21:00, capped, for revision. */
    fun revisionWindow(routine: Routine, slots: List<CachedSlot>, day: LocalDate, zone: ZoneId, taken: List<Pair<LocalTime, LocalTime>>): Pair<LocalTime, LocalTime>? {
        val bounds = LocalTime.of(9, 0) to LocalTime.of(21, 0)
        val blocks = (classes(slots, day, zone).map { it.start to it.end } + taken).filter { it.second > bounds.first && it.first < bounds.second }.sortedBy { it.first }
        var cursor = bounds.first
        var best: Pair<LocalTime, LocalTime>? = null
        for (b in blocks + listOf(bounds.second to bounds.second)) {
            val free = maxOf(cursor, bounds.first) to minOf(b.first, bounds.second)
            if (free.second > free.first) {
                val len = java.time.Duration.between(free.first, free.second).toMinutes()
                val bestLen = best?.let { java.time.Duration.between(it.first, it.second).toMinutes() } ?: 0
                if (len > bestLen) best = free
            }
            if (b.second > cursor) cursor = b.second
        }
        val window = best ?: return null
        if (java.time.Duration.between(window.first, window.second).toMinutes() < 60) return null
        return window.first to minOf(window.second, window.first.plusMinutes(revisionMinutes.toLong()))
    }

    /** Bedtime tonight: the latest, or earlier so that tomorrow's wake leaves the sleep he needs. */
    fun bedtime(routine: Routine, slots: List<CachedSlot>, tonight: LocalDate, zone: ZoneId): LocalTime? {
        if (!routine.enabled) return null
        val wake = wakeTime(routine, slots, tonight.plusDays(1), zone) ?: return routine.bedtimeLatest
        val needed = wake.minusMinutes((routine.sleepHours * 60).toLong())
        // wake 05:45 − 7.5 h = 22:15 the night before; a wake after 07:30 would
        // "need" a bedtime after midnight, which the latest caps.
        return if (needed > LocalTime.of(12, 0) && needed < routine.bedtimeLatest) needed else routine.bedtimeLatest
    }

    /** The routine's commitments for one day, in order. */
    fun day(routine: Routine, slots: List<CachedSlot>, day: LocalDate, zone: ZoneId): List<RoutineItem> {
        if (!routine.enabled) return emptyList()
        fun at(t: LocalTime) = day.atTime(t).atZone(zone)
        val items = mutableListOf<RoutineItem>()
        val busy = classes(slots, day, zone)
        val wake = wakeTime(routine, slots, day, zone)
        val gym = gymWindow(routine, slots, day, zone)
        val workout = routine.gymSplit[day.dayOfWeek]
        val gymTitle = workout?.let { "Gym — ${it.name}" } ?: "Gym"
        gym?.let {
            val afterClass = busy.firstOrNull()?.takeIf { c -> it.first > c.start }
            items +=
                RoutineItem(
                    "gym",
                    gymTitle,
                    at(it.first),
                    at(it.second),
                    routine.places["gym"],
                    afterClass?.let { c -> "after ${c.code}" },
                    workout?.exercises ?: emptyList(),
                )
        }
        if (day.dayOfWeek in routine.gymDays && gym == null) {
            items += RoutineItem("gym", "$gymTitle — skipped", at(busy.first().start), null, null, "${busy.first().code} at ${busy.first().start} leaves no window")
        }
        // Breakfast: after an early gym, else after waking; always before the
        // first class, and never before he is up.
        var breakfast =
            if (gym != null && gym.first <= wake.plusMinutes(60)) gym.second.plusMinutes(10)
            else wake.plusMinutes(routine.breakfastAfterWakeMinutes.toLong())
        busy.firstOrNull()?.start?.let { first -> if (breakfast.plusMinutes(20) > first) breakfast = maxOf(first.minusMinutes(30), wake.plusMinutes(15)) }
        items += RoutineItem("breakfast", "Breakfast", at(breakfast), null, routine.places["breakfast"])
        // Lunch: one o'clock, or around the class that sits on it — before a
        // class that starts then, after one that ends by three.
        var lunch = LocalTime.of(13, 0)
        busy.firstOrNull { it.start <= lunch && it.end > lunch }?.let { c ->
            lunch = if (c.start >= LocalTime.of(12, 30)) c.start.minusMinutes(40) else if (c.end <= LocalTime.of(15, 0)) c.end.plusMinutes(15) else c.start.minusMinutes(40)
        }
        items += RoutineItem("lunch", "Lunch", at(lunch), null, null)
        // Supper: the prep time, or after a class that runs past it.
        var supper = routine.supperPrep
        busy.firstOrNull { it.start <= supper && it.end > supper }?.let { supper = it.end.plusMinutes(15) }
        items += RoutineItem("supper", "Supper", at(supper), null, routine.places["supper"])
        // Revision: the longest free window left.
        val taken = listOfNotNull(gym, breakfast to breakfast.plusMinutes(30), lunch to lunch.plusMinutes(40), supper to supper.plusMinutes(60))
        revisionWindow(routine, slots, day, zone, taken)?.let { items += RoutineItem("revision", "Revision", at(it.first), at(it.second), routine.places["revision"]) }
        routine.windDown?.let { items += RoutineItem("wind_down", "Wind down", at(it), null, null, "phone down, tomorrow ready") }
        val bed = bedtime(routine, slots, day, zone)
        items += RoutineItem("sleep", "Sleep", at(bed), null, routine.places["sleep"], "up at ${wakeTime(routine, slots, day.plusDays(1), zone)}")
        return items.sortedBy { it.start }
    }
}
