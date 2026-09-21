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
 * The empty/default routine contains no assumptions about the owner's
 * lifestyle. It becomes active only when an explicit routine is supplied.
 */
data class Workout(
    val name: String,
    val exercises: List<String>,
    val targets: Map<String, String> = emptyMap(),
)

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
        /** Parse only values explicitly supplied by the owner/server. */
        fun fromJson(raw: String): Routine {
            val json = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return Routine()

            val configured = listOf(
                "gym",
                "meals",
                "revision",
                "morning",
                "night",
                "location_rules",
            ).any(json::containsKey)
            if (!configured) return Routine()

            fun obj(parent: JsonObject?, key: String): JsonObject? =
                parent?.get(key) as? JsonObject

            fun str(parent: JsonObject?, key: String): String? =
                (parent?.get(key) as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

            fun arr(parent: JsonObject?, key: String): JsonArray? =
                parent?.get(key) as? JsonArray

            val gym = obj(json, "gym")
            val days =
                arr(gym, "days")
                    ?.mapNotNull { DAY_CODES[it.jsonPrimitive.content.uppercase().take(3)] }
                    ?.toSet()
                    ?: emptySet()

            val workouts =
                obj(gym, "workouts")
                    ?.mapNotNull { (key, value) ->
                        val workout = value as? JsonObject ?: return@mapNotNull null
                        val name = str(workout, "name") ?: key
                        val entries = arr(workout, "exercises") ?: JsonArray(emptyList())
                        val exercises = mutableListOf<String>()
                        val targets = mutableMapOf<String, String>()

                        for (entry in entries) {
                            when (entry) {
                                is JsonPrimitive -> exercises += entry.content
                                is JsonObject -> {
                                    val exercise = str(entry, "name") ?: continue
                                    exercises += exercise
                                    val sets = (entry["sets"] as? JsonPrimitive)?.content
                                    val reps = (entry["reps"] as? JsonPrimitive)?.content
                                    if (sets != null && reps != null) {
                                        targets[exercise] = "$" + "{sets} × $" + "{reps}"
                                    }
                                }
                                else -> Unit
                            }
                        }

                        key to Workout(name, exercises, targets)
                    }
                    ?.toMap()
                    ?: emptyMap()

            val split =
                obj(gym, "split")
                    ?.mapNotNull { (day, value) ->
                        val dayOfWeek = DAY_CODES[day.uppercase().take(3)]
                            ?: return@mapNotNull null
                        val workoutId = (value as? JsonPrimitive)?.content
                            ?: return@mapNotNull null
                        workouts[workoutId]?.let { dayOfWeek to it }
                    }
                    ?.toMap()
                    ?: emptyMap()

            val morning = obj(json, "morning")
            val meals = obj(json, "meals")
            val breakfast = obj(meals, "breakfast")
            val supper = obj(meals, "supper")
            val revision = obj(json, "revision")
            val night = obj(json, "night")
            val rules = obj(json, "location_rules")

            return Routine(
                enabled = true,
                gymDays = days,
                gymSplit = split,
                gymStart = str(gym, "start")?.let(::clock),
                gymMinutes = str(gym, "minutes")?.toIntOrNull(),
                wakeTarget = str(morning, "wake_target")?.let(::clock),
                breakfastAfterWakeMinutes = str(breakfast, "after_wake_minutes")?.toIntOrNull(),
                supperPrep = str(supper, "prep_start")?.let(::clock),
                revisionMinutes =
                    if (revision != null) {
                        str(revision, "minutes")?.toIntOrNull() ?: 120
                    } else {
                        null
                    },
                windDown = str(night, "wind_down_start")?.let(::clock),
                bedtimeLatest = str(night, "bedtime")?.let(::clock),
                sleepHours = str(night, "sleep_hours")?.toDoubleOrNull(),
                places =
                    listOfNotNull(
                        str(rules, "gym")?.let { "gym" to it },
                        str(rules, "breakfast")?.let { "breakfast" to it },
                        str(rules, "supper")?.let { "supper" to it },
                        str(rules, "sleep")?.let { "sleep" to it },
                        arr(rules, "revision")
                            ?.firstOrNull()
                            ?.jsonPrimitive
                            ?.content
                            ?.takeIf { it.isNotBlank() }
                            ?.let { "revision" to it },
                    ).toMap(),
            )
        }

        private val DAY_CODES =
            mapOf(
                "MON" to DayOfWeek.MONDAY,
                "TUE" to DayOfWeek.TUESDAY,
                "WED" to DayOfWeek.WEDNESDAY,
                "THU" to DayOfWeek.THURSDAY,
                "FRI" to DayOfWeek.FRIDAY,
                "SAT" to DayOfWeek.SATURDAY,
                "SUN" to DayOfWeek.SUNDAY,
            )

        private fun clock(value: String): LocalTime? =
            runCatching { LocalTime.parse(value.trim().take(5)) }.getOrNull()
    }
}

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
    private data class Busy(
        val start: LocalTime,
        val end: LocalTime,
        val code: String,
    )

    private fun classes(
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
    ): List<Busy> =
        slots
            .filter { it.weekday == day.dayOfWeek.value - 1 }
            .mapNotNull { slot ->
                val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull()
                    ?: return@mapNotNull null
                val end = runCatching { LocalTime.parse(slot.endTime) }
                    .getOrNull()
                    ?: start.plusHours(1)
                Busy(start, end, slot.courseCode)
            }
            .sortedBy { it.start }

    fun wakeTime(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
    ): LocalTime? {
        if (!routine.enabled) return null
        val baseWake = routine.wakeTarget ?: return null

        val firstClass = classes(slots, day, zone).firstOrNull()?.start
        var wake = baseWake
        if (firstClass != null && firstClass.minusMinutes(75) < wake) {
            wake = firstClass.minusMinutes(75)
        }

        val gymStart = routine.gymStart
        if (
            gymStart != null &&
            day.dayOfWeek in routine.gymDays &&
            gymWindow(routine, slots, day, zone)?.first == gymStart
        ) {
            wake = minOf(wake, gymStart.minusMinutes(20))
        }

        return maxOf(wake, LocalTime.of(5, 0))
    }

    fun gymWindow(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
    ): Pair<LocalTime, LocalTime>? {
        if (!routine.enabled || day.dayOfWeek !in routine.gymDays) return null

        val start = routine.gymStart ?: return null
        val minutes = routine.gymMinutes ?: return null
        val early = start to start.plusMinutes(minutes.toLong())

        val busy = classes(slots, day, zone)
        val firstClass = busy.firstOrNull() ?: return early

        if (firstClass.start >= early.second.plusMinutes(90)) return early

        val after = firstClass.end.plusMinutes(15)
        val end = after.plusMinutes(minutes.toLong())
        val nextClass = busy.getOrNull(1)

        return if (
            (nextClass == null || nextClass.start >= end.plusMinutes(30)) &&
            end <= LocalTime.of(12, 0)
        ) {
            after to end
        } else {
            null
        }
    }

    fun revisionWindow(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        taken: List<Pair<LocalTime, LocalTime>>,
    ): Pair<LocalTime, LocalTime>? {
        if (!routine.enabled) return null
        val revisionMinutes = routine.revisionMinutes ?: return null
        if (revisionMinutes <= 0) return null

        val bounds = LocalTime.of(9, 0) to LocalTime.of(21, 0)
        val blocks =
            (classes(slots, day, zone).map { it.start to it.end } + taken)
                .filter { it.second > bounds.first && it.first < bounds.second }
                .sortedBy { it.first }

        var cursor = bounds.first
        var best: Pair<LocalTime, LocalTime>? = null

        for (block in blocks + listOf(bounds.second to bounds.second)) {
            val free = maxOf(cursor, bounds.first) to minOf(block.first, bounds.second)
            if (free.second > free.first) {
                val minutes =
                    java.time.Duration.between(free.first, free.second).toMinutes()
                val bestMinutes =
                    best?.let {
                        java.time.Duration.between(it.first, it.second).toMinutes()
                    } ?: 0
                if (minutes > bestMinutes) best = free
            }
            if (block.second > cursor) cursor = block.second
        }

        val window = best ?: return null
        if (java.time.Duration.between(window.first, window.second).toMinutes() < 60) {
            return null
        }

        return window.first to
            minOf(window.second, window.first.plusMinutes(revisionMinutes.toLong()))
    }

    fun bedtime(
        routine: Routine,
        slots: List<CachedSlot>,
        tonight: LocalDate,
        zone: ZoneId,
    ): LocalTime? {
        if (!routine.enabled) return null

        val latest = routine.bedtimeLatest ?: return null
        val wake = wakeTime(routine, slots, tonight.plusDays(1), zone)
            ?: return latest
        val sleepHours = routine.sleepHours
            ?: return latest

        val needed = wake.minusMinutes((sleepHours * 60).toLong())
        return if (needed > LocalTime.of(12, 0) && needed < latest) {
            needed
        } else {
            latest
        }
    }

    fun day(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
    ): List<RoutineItem> {
        if (!routine.enabled) return emptyList()

        fun at(time: LocalTime) = day.atTime(time).atZone(zone)

        val items = mutableListOf<RoutineItem>()
        val busy = classes(slots, day, zone)
        val wake = wakeTime(routine, slots, day, zone)
        val gym = gymWindow(routine, slots, day, zone)
        val workout = routine.gymSplit[day.dayOfWeek]
        val gymTitle = workout?.let { "Gym — $" + "{it.name}" } ?: "Gym"

        gym?.let { window ->
            val afterClass = busy.firstOrNull()?.takeIf { window.first > it.start }
            items +=
                RoutineItem(
                    key = "gym",
                    title = gymTitle,
                    start = at(window.first),
                    end = at(window.second),
                    place = routine.places["gym"],
                    note = afterClass?.let { "after $" + "{it.code}" },
                    exercises = workout?.exercises ?: emptyList(),
                )
        }

        val breakfastDelay = routine.breakfastAfterWakeMinutes
        if (wake != null && breakfastDelay != null) {
            var breakfast = wake.plusMinutes(breakfastDelay.toLong())
            busy.firstOrNull()?.start?.let { first ->
                if (breakfast.plusMinutes(20) > first) {
                    breakfast = maxOf(first.minusMinutes(30), wake.plusMinutes(15))
                }
            }
            items += RoutineItem(
                key = "breakfast",
                title = "Breakfast",
                start = at(breakfast),
                end = null,
                place = routine.places["breakfast"],
            )
        }

        val supperStart = routine.supperPrep
        val supper =
            supperStart?.let { base ->
                var value = base
                busy.firstOrNull { it.start <= value && it.end > value }
                    ?.let { value = it.end.plusMinutes(15) }
                value
            }
        supper?.let {
            items += RoutineItem(
                key = "supper",
                title = "Supper",
                start = at(it),
                end = null,
                place = routine.places["supper"],
            )
        }

        val taken =
            listOfNotNull(
                gym,
                breakfastDelay?.let { delay ->
                    wake?.let { it to it.plusMinutes(delay.toLong()) }
                },
                supper?.let { it to it.plusMinutes(60) },
            )

        revisionWindow(routine, slots, day, zone, taken)?.let {
            items += RoutineItem(
                key = "revision",
                title = "Revision",
                start = at(it.first),
                end = at(it.second),
                place = routine.places["revision"],
            )
        }

        routine.windDown?.let {
            items += RoutineItem(
                key = "wind_down",
                title = "Wind down",
                start = at(it),
                end = null,
                place = null,
                note = "phone down, tomorrow ready",
            )
        }

        bedtime(routine, slots, day, zone)?.let { bedtime ->
            val nextWake = wakeTime(routine, slots, day.plusDays(1), zone)
            items += RoutineItem(
                key = "sleep",
                title = "Sleep",
                start = at(bedtime),
                end = null,
                place = routine.places["sleep"],
                note = nextWake?.let { w -> "up at $" + "{w}" },
            )
        }

        return items.sortedBy { it.start }
    }
}
