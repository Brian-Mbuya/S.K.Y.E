package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ReminderEventEntity
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

/** A recurring chore he stated: laundry every 7 days, Saturdays, about 90 minutes. */
data class Chore(val name: String, val everyDays: Int = 7, val day: DayOfWeek? = null, val minutes: Int = 60)

/**
 * Something he does on one day of every week (2026-09-28: "Saturday and Sunday are different
 * from every other day, church on Sunday at 10 till one … Rotaract every Wednesday 7–9pm"). It
 * is a commitment like a class: the day is planned around it, and nothing is put on top of it.
 */
data class WeeklyBlock(val name: String, val day: DayOfWeek, val start: LocalTime, val end: LocalTime, val place: String? = null)

/**
 * Something he does again and again, at about a time, that can move (2026-10-08, Brian: "I can't add
 * a task that repeats — say I want to watch a movie every night at 10pm, but not fixed and can be
 * moved"). Planned on its days at [at] when that is free, else at the nearest free time within two
 * hours; the replan moves it like revision; "not today" drops one evening of it.
 */
data class Habit(
    val name: String,
    /** Its days; empty is every day. */
    val days: Set<DayOfWeek> = emptySet(),
    val at: LocalTime,
    val minutes: Int = 60,
) {
    val key: String get() = "habit:" + name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')

    fun on(day: DayOfWeek): Boolean = days.isEmpty() || day in days
}

/**
 * What one day of his week protects (2026-10-07, his repair notes: "Friday — no gym, no early wake;
 * Saturday — no 05:00 wake, no study at night; Sunday — no 05:00 wake, church respected"). One
 * generic rule per day, kept in the routine and editable like the rest of it — not `if (friday)`
 * in the planner. A class still wins: a 07:00 class on a protected morning is still a 05:45 wake.
 */
data class DayRule(
    /** Not up before this unless a class, or his own alarm, says so. */
    val earliestWake: LocalTime? = null,
    /** No gym planned that day. */
    val noGym: Boolean = false,
    /** No revision planned after this. */
    val studyUntil: LocalTime? = null,
)

data class Routine(
    val enabled: Boolean = false,
    val gymDays: Set<DayOfWeek> = emptySet(),
    val gymSplit: Map<DayOfWeek, Workout> = emptyMap(),
    /**
     * The rotation, in order — [Push, Pull, Legs, Push, Pull]. Unlike a fixed
     * day→workout map, the cycle **carries forward**: a session missed on
     * Monday is what Tuesday shows, so "each twice a week" holds even when a
     * day slips. Empty means fall back to [gymSplit].
     */
    val gymCycle: List<Workout> = emptyList(),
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
    val chores: List<Chore> = emptyList(),
    /** His weekly commitments: church, Rotaract, a club — each on its day, at its hours. */
    val weekly: List<WeeklyBlock> = emptyList(),
    /** When the gym is open, by day, where it differs ("Saturdays 9 till 1"): a gym block is only planned inside it. */
    val gymOpen: Map<DayOfWeek, Pair<LocalTime, LocalTime>> = emptyMap(),
    /** What each day protects ([DayRule]). */
    val dayRules: Map<DayOfWeek, DayRule> = emptyMap(),
    /** What he does again and again, at about a time, movable ([Habit]). */
    val habits: List<Habit> = emptyList(),
    /**
     * When he really trains, learned from his sessions (repair notes G, 2026-10-08): on a day with no
     * class it is where the gym goes, not [gymStart]. Never stored with the routine — the learning sets it.
     */
    val gymLearned: LocalTime? = null,
) {
    /** The timetable with his weekly blocks in it, as the planner sees a day's fixed things. */
    fun withWeekly(slots: List<CachedSlot>): List<CachedSlot> =
        if (weekly.isEmpty()) slots
        else slots + weekly.map { b -> CachedSlot("weekly:${b.name}:${b.day}", "", b.name, b.name, b.day.value - 1, b.start.toString(), b.end.toString(), b.place, "") }

    /**
     * The same shape [fromJson] reads, so the settings editor round-trips
     * what he typed and nothing else; a null field is left out, not defaulted.
     */
    fun toJson(): String {
        val root = mutableMapOf<String, JsonElement>()
        if (gymDays.isNotEmpty() || gymStart != null || gymOpen.isNotEmpty()) {
            val gym = mutableMapOf<String, JsonElement>()
            gym["days"] = JsonArray(gymDays.sortedBy { it.value }.map { JsonPrimitive(it.name.take(3)) })
            gymStart?.let { gym["start"] = JsonPrimitive(it.toString()) }
            if (gymOpen.isNotEmpty()) gym["open"] = JsonObject(gymOpen.entries.sortedBy { it.key.value }.associate { (d, w) -> d.name.take(3) to JsonPrimitive("${w.first}-${w.second}") })
            gymMinutes?.let { gym["minutes"] = JsonPrimitive(it.toString()) }
            if (gymSplit.isNotEmpty() || gymCycle.isNotEmpty()) {
                val workouts = (gymSplit.values + gymCycle).distinctBy { it.name }
                gym["workouts"] =
                    JsonObject(
                        workouts.associate { w ->
                            w.name.lowercase().replace(Regex("[^a-z0-9]+"), "_") to
                                JsonObject(
                                    mapOf(
                                        "name" to JsonPrimitive(w.name),
                                        "exercises" to
                                            JsonArray(
                                                w.exercises.map { e ->
                                                    val target = w.targets[e]
                                                    if (target == null) JsonPrimitive(e)
                                                    else {
                                                        val (sets, reps) = target.split("×").map { it.trim() }.let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
                                                        JsonObject(mapOf("name" to JsonPrimitive(e), "sets" to JsonPrimitive(sets), "reps" to JsonPrimitive(reps)))
                                                    }
                                                }
                                            ),
                                    )
                                )
                        }
                    )
                gym["split"] = JsonObject(gymSplit.entries.associate { (d, w) -> d.name.take(3) to JsonPrimitive(w.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")) })
            }
            if (gymCycle.isNotEmpty()) {
                gym["cycle"] = JsonArray(gymCycle.map { JsonPrimitive(it.name.lowercase().replace(Regex("[^a-z0-9]+"), "_")) })
            }
            root["gym"] = JsonObject(gym)
        }
        wakeTarget?.let { root["morning"] = JsonObject(mapOf("wake_target" to JsonPrimitive(it.toString()))) }
        val meals = mutableMapOf<String, JsonElement>()
        breakfastAfterWakeMinutes?.let { meals["breakfast"] = JsonObject(mapOf("after_wake_minutes" to JsonPrimitive(it.toString()))) }
        supperPrep?.let { meals["supper"] = JsonObject(mapOf("prep_start" to JsonPrimitive(it.toString()))) }
        if (meals.isNotEmpty()) root["meals"] = JsonObject(meals)
        revisionMinutes?.let { root["revision"] = JsonObject(mapOf("minutes" to JsonPrimitive(it.toString()))) }
        val night = mutableMapOf<String, JsonElement>()
        windDown?.let { night["wind_down_start"] = JsonPrimitive(it.toString()) }
        bedtimeLatest?.let { night["bedtime"] = JsonPrimitive(it.toString()) }
        sleepHours?.let { night["sleep_hours"] = JsonPrimitive(it.toString()) }
        if (night.isNotEmpty()) root["night"] = JsonObject(night)
        if (places.isNotEmpty()) {
            root["location_rules"] =
                JsonObject(places.mapValues { (k, v) -> if (k == "revision") JsonArray(listOf(JsonPrimitive(v))) else JsonPrimitive(v) })
        }
        if (chores.isNotEmpty()) {
            root["chores"] =
                JsonArray(
                    chores.map { c ->
                        JsonObject(
                            listOfNotNull(
                                "name" to JsonPrimitive(c.name),
                                "every_days" to JsonPrimitive(c.everyDays.toString()),
                                c.day?.let { "day" to JsonPrimitive(it.name.take(3)) },
                                "minutes" to JsonPrimitive(c.minutes.toString()),
                            ).toMap()
                        )
                    }
                )
        }
        if (weekly.isNotEmpty()) {
            root["weekly"] =
                JsonArray(
                    weekly.map { b ->
                        JsonObject(listOfNotNull("name" to JsonPrimitive(b.name), "day" to JsonPrimitive(b.day.name.take(3)), "start" to JsonPrimitive(b.start.toString()), "end" to JsonPrimitive(b.end.toString()), b.place?.let { "place" to JsonPrimitive(it) }).toMap())
                    },
                )
        }
        if (habits.isNotEmpty()) {
            root["habits"] =
                JsonArray(
                    habits.map { h ->
                        JsonObject(
                            listOfNotNull(
                                "name" to JsonPrimitive(h.name),
                                "at" to JsonPrimitive(h.at.toString()),
                                "minutes" to JsonPrimitive(h.minutes.toString()),
                                if (h.days.isEmpty()) null else "days" to JsonArray(h.days.sortedBy { it.value }.map { JsonPrimitive(it.name.take(3)) }),
                            ).toMap(),
                        )
                    },
                )
        }
        if (dayRules.isNotEmpty()) {
            root["day_rules"] =
                JsonObject(
                    dayRules.entries.sortedBy { it.key.value }.associate { (d, r) ->
                        d.name.take(3) to
                            JsonObject(
                                listOfNotNull(
                                    r.earliestWake?.let { "earliest_wake" to JsonPrimitive(it.toString()) },
                                    if (r.noGym) "no_gym" to JsonPrimitive(true) else null,
                                    r.studyUntil?.let { "study_until" to JsonPrimitive(it.toString()) },
                                ).toMap(),
                            )
                    },
                )
        }
        return JsonObject(root).toString()
    }

    companion object {
        /**
         * The plan Jarvis proposes when asked to be the brain (2026-09-22):
         * a Push / Pull / Legs+Core rotation Mon–Fri that carries missed days
         * forward, two meals, revision, wake and sleep the planner then
         * centres on each day's first class. He accepts it in one tap and
         * edits any of it; nothing is assumed behind his back.
         */
        fun jarvisPlan(): Routine {
            val push =
                Workout(
                    "Push",
                    listOf("Bench press", "Incline dumbbell press", "Seated shoulder press", "Lateral raises", "Triceps pushdown"),
                    mapOf("Bench press" to "4 × 8", "Incline dumbbell press" to "4 × 8", "Seated shoulder press" to "4 × 10", "Lateral raises" to "3 × 12", "Triceps pushdown" to "3 × 12"),
                )
            val pull =
                Workout(
                    "Pull",
                    listOf("Lat pulldown", "Seated row", "Face pulls", "Barbell curl", "Hammer curl"),
                    mapOf("Lat pulldown" to "4 × 8", "Seated row" to "4 × 8", "Face pulls" to "3 × 15", "Barbell curl" to "3 × 10", "Hammer curl" to "3 × 12"),
                )
            val legs =
                Workout(
                    "Legs + Core",
                    listOf("Squat", "Romanian deadlift", "Leg press", "Calf raise", "Plank", "Hanging knee raise"),
                    mapOf("Squat" to "4 × 8", "Romanian deadlift" to "4 × 8", "Leg press" to "3 × 12", "Calf raise" to "4 × 15", "Plank" to "3 × 45 s", "Hanging knee raise" to "3 × 12"),
                )
            return Routine(
                enabled = true,
                gymDays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
                gymCycle = listOf(push, pull, legs, push, pull),
                gymStart = LocalTime.of(6, 0),
                gymMinutes = 60,
                wakeTarget = LocalTime.of(6, 30),
                breakfastAfterWakeMinutes = 45,
                supperPrep = LocalTime.of(19, 0),
                revisionMinutes = 120,
                windDown = LocalTime.of(21, 30),
                bedtimeLatest = LocalTime.of(23, 0),
                sleepHours = 7.5,
            )
        }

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
                "chores",
                "weekly",
                "day_rules",
                "habits",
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
                                        targets[exercise] = "$sets × $reps"
                                    }
                                }
                                else -> Unit
                            }
                        }

                        key to Workout(name, exercises, targets)
                    }
                    ?.toMap()
                    ?: emptyMap()

            val cycle =
                arr(gym, "cycle")
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.let { id -> workouts[id] } }
                    ?: emptyList()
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
            val chores =
                arr(json, "chores")?.mapNotNull { entry ->
                    val c = entry as? JsonObject ?: return@mapNotNull null
                    val name = str(c, "name") ?: return@mapNotNull null
                    Chore(
                        name = name,
                        everyDays = str(c, "every_days")?.toIntOrNull()?.coerceIn(1, 60) ?: 7,
                        day = str(c, "day")?.let { DAY_CODES[it.uppercase().take(3)] },
                        minutes = str(c, "minutes")?.toIntOrNull()?.coerceIn(10, 480) ?: 60,
                    )
                } ?: emptyList()

            return Routine(
                enabled = true,
                gymDays = days,
                gymSplit = split,
                gymCycle = cycle,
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
                chores = chores,
                weekly =
                    arr(json, "weekly")?.mapNotNull { entry ->
                        val w = entry as? JsonObject ?: return@mapNotNull null
                        val name = str(w, "name") ?: return@mapNotNull null
                        val day = str(w, "day")?.let { DAY_CODES[it.uppercase().take(3)] } ?: return@mapNotNull null
                        val start = str(w, "start")?.let(::clock) ?: return@mapNotNull null
                        val end = str(w, "end")?.let(::clock)?.takeIf { it.isAfter(start) } ?: return@mapNotNull null
                        WeeklyBlock(name, day, start, end, str(w, "place"))
                    } ?: emptyList(),
                gymOpen =
                    (gym?.get("open") as? JsonObject)?.mapNotNull { (k, v) ->
                        val day = DAY_CODES[k.uppercase().take(3)] ?: return@mapNotNull null
                        val (a, b) = (v as? JsonPrimitive)?.content?.split('-')?.map { it.trim() }?.takeIf { it.size == 2 } ?: return@mapNotNull null
                        val open = clock(a) ?: return@mapNotNull null
                        val close = clock(b)?.takeIf { it.isAfter(open) } ?: return@mapNotNull null
                        day to (open to close)
                    }?.toMap() ?: emptyMap(),
                dayRules =
                    obj(json, "day_rules")?.mapNotNull { (k, v) ->
                        val day = DAY_CODES[k.uppercase().take(3)] ?: return@mapNotNull null
                        val r = v as? JsonObject ?: return@mapNotNull null
                        day to DayRule(str(r, "earliest_wake")?.let(::clock), str(r, "no_gym") == "true", str(r, "study_until")?.let(::clock))
                    }?.toMap() ?: emptyMap(),
                habits =
                    arr(json, "habits")?.mapNotNull { e ->
                        val h = e as? JsonObject ?: return@mapNotNull null
                        val name = str(h, "name") ?: return@mapNotNull null
                        val at = str(h, "at")?.let(::clock) ?: return@mapNotNull null
                        Habit(
                            name,
                            arr(h, "days")?.mapNotNull { d -> DAY_CODES[(d as? JsonPrimitive)?.content.orEmpty().uppercase().take(3)] }?.toSet() ?: emptySet(),
                            at,
                            str(h, "minutes")?.toIntOrNull()?.coerceIn(10, 480) ?: 60,
                        )
                    } ?: emptyList(),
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

/**
 * What he told Jarvis about his week on 2026-09-28, added once to a routine he already keeps:
 * church Sundays 10–13, Rotaract Wednesdays 19–21, and the gym open 9–13 on Saturdays. Only
 * what is missing is added. A block he later removes stays removed, because this runs once.
 */
object RoutineSeeds {
    const val KEY = "seeded_2026_09_28"

    val STATED =
        listOf(
            WeeklyBlock("Church", DayOfWeek.SUNDAY, LocalTime.of(10, 0), LocalTime.of(13, 0), "CHURCH"),
            WeeklyBlock("Rotaract", DayOfWeek.WEDNESDAY, LocalTime.of(19, 0), LocalTime.of(21, 0), null),
        )
    val GYM_OPEN = mapOf(DayOfWeek.SATURDAY to (LocalTime.of(9, 0) to LocalTime.of(13, 0)))

    /** [routine] with what he said and it lacks, or null when there is nothing to add (or no routine to add to). */
    fun stated(routine: Routine): Routine? {
        if (!routine.enabled) return null
        val weekly = routine.weekly + STATED.filter { s -> routine.weekly.none { it.name.equals(s.name, ignoreCase = true) } }
        val open = GYM_OPEN + routine.gymOpen
        return routine.copy(weekly = weekly, gymOpen = open).takeIf { it != routine }
    }

    const val KEY_2026_10_01 = "stated_2026_10_01"

    const val KEY_2026_10_07 = "stated_2026_10_07"

    const val KEY_2026_10_10 = "stated_2026_10_10"

    /**
     * What he said on 2026-10-10: "I only revise at the library". Revision is planned there (a trip, said with
     * its leave time), never as "revise" while he sits at home. Applied once; a place he sets himself stands.
     */
    fun stated20261010(routine: Routine): Routine? {
        if (!routine.enabled || routine.places.containsKey("revision")) return null
        return routine.copy(places = routine.places + ("revision" to "LIBRARY"))
    }

    /** His days, as his repair notes put them (2026-10-07): Friday no gym and no early wake; Saturday and Sunday no 05:00 wake; no study on Saturday night. */
    val DAY_RULES =
        mapOf(
            DayOfWeek.FRIDAY to DayRule(earliestWake = LocalTime.of(7, 0), noGym = true),
            DayOfWeek.SATURDAY to DayRule(earliestWake = LocalTime.of(7, 0), studyUntil = LocalTime.of(18, 0)),
            DayOfWeek.SUNDAY to DayRule(earliestWake = LocalTime.of(7, 0)),
        )

    /** [routine] with the day rules he stated and it lacks; null when nothing to add. A day he edits keeps his edit. */
    fun stated20261007(routine: Routine): Routine? {
        if (!routine.enabled) return null
        return routine.copy(dayRules = DAY_RULES + routine.dayRules).takeIf { it != routine }
    }

    /**
     * What he said just after midnight on 2026-10-01, applied once: "not going to the gym anytime
     * soon" — the gym days come off (the workouts stay, for when he goes back); and sleep is "minimal
     * six hours based on my schedule, but it's not fixed" — the need is six hours, and the fixed wake,
     * bedtime and wind-down (Jarvis's own 2026-09-22 plan, never his) give way to his alarms, his
     * classes and his real mornings. Null when there is nothing to change.
     */
    const val KEY_2026_10_19 = "stated_2026_10_19"

    /** His sleep need from the guidance for his age, once (2026-10-19): 7.5 h, inside 7–9 h for 18–25. */
    fun stated20261019(routine: Routine): Routine? {
        if (!routine.enabled) return null
        return routine.copy(sleepHours = 7.5).takeIf { it != routine }
    }

    fun stated20261001(routine: Routine): Routine? {
        if (!routine.enabled) return null
        return routine.copy(gymDays = emptySet(), sleepHours = 6.0, wakeTarget = null, bedtimeLatest = null, windDown = null)
            .takeIf { it != routine }
    }

    const val KEY_2026_11_15 = "stated_2026_11_15"

    /**
     * The week he asked for on 2026-11-15 ("just give me the normal gym workout for a week — this
     * is the only thing you load in it"): a standard four-day upper/lower rotation, every muscle
     * twice a week — the shape the training literature keeps landing on for someone past the first
     * months. Loaded once, as a [Routine.gymCycle] so a missed day carries forward; a split or
     * cycle he has set himself is never touched, and a day he marked no-gym (Friday) stays out.
     */
    fun weeklyGymPlan(): List<Workout> {
        val upperA =
            Workout(
                "Upper A",
                listOf("Bench press", "Seated row", "Seated shoulder press", "Lat pulldown", "Barbell curl", "Triceps pushdown"),
                mapOf(
                    "Bench press" to "4 × 8", "Seated row" to "4 × 8", "Seated shoulder press" to "3 × 10",
                    "Lat pulldown" to "3 × 10", "Barbell curl" to "3 × 12", "Triceps pushdown" to "3 × 12",
                ),
            )
        val lowerA =
            Workout(
                "Lower A",
                listOf("Squat", "Romanian deadlift", "Leg press", "Calf raise", "Plank"),
                mapOf("Squat" to "4 × 8", "Romanian deadlift" to "3 × 10", "Leg press" to "3 × 12", "Calf raise" to "4 × 15", "Plank" to "3 × 45 s"),
            )
        val upperB =
            Workout(
                "Upper B",
                listOf("Overhead press", "Incline dumbbell press", "One-arm dumbbell row", "Lat pulldown", "Lateral raises", "Hammer curl"),
                mapOf(
                    "Overhead press" to "4 × 8", "Incline dumbbell press" to "3 × 10", "One-arm dumbbell row" to "3 × 10",
                    "Lat pulldown" to "3 × 10", "Lateral raises" to "3 × 15", "Hammer curl" to "3 × 12",
                ),
            )
        val lowerB =
            Workout(
                "Lower B",
                listOf("Deadlift", "Bulgarian split squat", "Leg curl", "Calf raise", "Hanging knee raise"),
                mapOf("Deadlift" to "3 × 6", "Bulgarian split squat" to "3 × 10", "Leg curl" to "3 × 12", "Calf raise" to "4 × 15", "Hanging knee raise" to "3 × 12"),
            )
        return listOf(upperA, lowerA, upperB, lowerB)
    }

    /**
     * [routine] with the 2026-11-15 week loaded, or null when he already keeps a plan of his own
     * (a split or cycle he typed stands; Skye's own 09-22 Push/Pull/Legs proposal is replaced). Days only where he has none: Mon, Tue, Thu and
     * Saturday — Friday is his no-gym day and Sunday is church — four sessions, each half of the
     * body twice. The hour stays his: a stated or learned start is kept; only when there is none
     * does 17:00 stand in (the gym closes at 19:00, his word on 2026-11-04), an hour the planner
     * still moves around classes and never plants before Saturday's 09:00 opening.
     */
    fun stated20261115(routine: Routine): Routine? {
        if (!routine.enabled) return null
        // Skye's own 2026-09-22 proposal (Push / Pull / Legs + Core, Mon–Fri at 06:00, an hour he never
        // rose for) is hers to replace; a split or cycle he typed himself stands untouched.
        val proposal = Routine.jarvisPlan()
        val hers = routine.gymSplit.isEmpty() && routine.gymCycle.map { it.name } == proposal.gymCycle.map { it.name }
        if (!hers && (routine.gymCycle.isNotEmpty() || routine.gymSplit.isNotEmpty())) return null
        val ownDays = routine.gymDays.takeIf { !(hers && it == proposal.gymDays) } ?: emptySet()
        val ownStart = routine.gymStart.takeIf { !(hers && it == proposal.gymStart) }
        val days =
            ownDays.ifEmpty { setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY) }
                .filterNot { routine.dayRules[it]?.noGym == true }.toSet()
        if (days.isEmpty()) return null
        return routine.copy(
            gymDays = days,
            gymCycle = weeklyGymPlan(),
            gymStart = ownStart ?: LocalTime.of(17, 0),
            gymMinutes = routine.gymMinutes ?: 70,
        )
    }
}

/** What the day's plan reads besides the routine: what revision is for, and when each chore was last done. */
data class PlanInputs(
    val focus: String? = null,
    /**
     * What revision is for on another day, when [focus] is the exam season's "COSC 472 for Tue": worked out for
     * that day (2026-10-12, his phone: Tuesday's block, after Tuesday's 472 class, said "COSC 472 for Tue").
     */
    val focusOn: ((LocalDate) -> String?)? = null,
    val choreDoneOn: Map<String, LocalDate> = emptyMap(),
    /** The dates a gym session was actually done, so a missed one carries forward. */
    val gymDoneDates: Set<LocalDate> = emptySet(),
    /**
     * Every assessment ahead, as (when, "COSC 451 CAT"). Revision on a day is for
     * the nearest one still *after* that block — worked out per day, so Thursday's
     * block never says "(CAT tomorrow)" about Thursday's own CAT (2026-09-23).
     */
    val assessments: List<Pair<java.time.LocalDateTime, String>> = emptyList(),
    /**
     * Timed things that are not classes — an online class's reminder, a form
     * closing — per day, as (start, end). Revision is never planned on top of them.
     */
    val busy: Map<LocalDate, List<Pair<LocalTime, LocalTime>>> = emptyMap(),
    /**
     * When he actually revises, learned from what the phone saw
     * ([com.jarvis.app.brain.Recurring]); the planner puts revision there when
     * the time is free. Null until enough days are on record.
     */
    val revisionAt: LocalTime? = null,
    /**
     * The mornings he set an alarm for himself ("wake me up at 8"), by day: that alarm is the
     * wake, and the night before is planned back from it (2026-10-01).
     */
    val alarms: Map<LocalDate, LocalTime> = emptyMap(),
    /**
     * When he really gets up on a morning with nothing early, from his own mornings (the watch,
     * else the screen): the wake for a free day when he gave no target. Null until enough mornings.
     */
    val usualWake: LocalTime? = null,
    /**
     * The one morning a late night moved ([RoutinePlanner.lateUsual]): its date and wake. Only that
     * morning — at 04:41 the moved wake (10:41) leaked into the next night's plan as a 04:41 bedtime
     * (2026-10-09).
     */
    val lateWake: Pair<LocalDate, LocalTime>? = null,
) {
    /** The usual wake on [date]: the moved one for the morning after a late night, else the usual. */
    fun usualOn(date: LocalDate): LocalTime? = lateWake?.takeIf { it.first == date }?.second ?: usualWake
}

data class RoutineItem(
    val key: String,
    val title: String,
    val start: ZonedDateTime,
    val end: ZonedDateTime?,
    val place: String?,
    val note: String? = null,
    val exercises: List<String> = emptyList(),
    /** True for a gym session that slid off a missed earlier day this week. */
    val carried: Boolean = false,
)

object RoutinePlanner {
    /** An assessment with a date and no time: due by the end of the day, never a sitting to plan around (2026-10-27). */
    val UNTIMED: LocalTime = LocalTime.of(23, 59)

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

    /** How long before the first class he needs to be up. */
    const val CLASS_PREP_MINUTES = 75L

    /**
     * The wake for [day], and whether something real sets it. In order (2026-10-01):
     *  - his own alarm — he said when he gets up ("Wake up" 08:00), so that is the wake;
     *  - else the latest of what he stated ([Routine.wakeTarget]) or, with none, his real
     *    mornings ([usual]) — pulled earlier by the first class and a gym block that day.
     * Firm when his alarm, a stated target, a class or the gym sets it; his usual morning is not
     * firm, so a free day never nags him awake.
     */
    private fun wakeOf(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        alarm: LocalTime?,
        usual: LocalTime?,
    ): Pair<LocalTime, Boolean>? {
        if (!routine.enabled) return null
        if (alarm != null) return alarm to true

        // His real mornings bound a stated time (2026-10-28, Brian: "i've never even woken up that early"): a wake target
        // or a gym hour more than [EARLY_SLACK_MINUTES] before when he really gets up does not set the wake. Rhythm still
        // offers to move the stated time; a class still sets the wake, being there is not optional.
        var wake: LocalTime? = routine.wakeTarget?.takeIf { keeps(it, usual) } ?: usual ?: routine.wakeTarget
        var firm = routine.wakeTarget != null && keeps(routine.wakeTarget, usual)
        // A protected morning: not before its earliest wake (a free Saturday is not a 05:00 start).
        val earliest = routine.dayRules[day.dayOfWeek]?.earliestWake
        if (earliest != null && wake != null && wake < earliest) wake = earliest
        // Only a morning commitment sets the wake (2026-10-14, the robot: Wednesday's 19:00 Rotaract, a weekly block,
        // set "up at 17:45" — a 14 h 45 sleep plan on a day with no class).
        val firstClass = classes(routine.withWeekly(slots), day, zone).firstOrNull()?.start?.takeIf { it < LATEST_SETTING_START }
        if (firstClass != null) {
            // A class wins over a protected morning: being there is not optional.
            val byClass = firstClass.minusMinutes(CLASS_PREP_MINUTES)
            val w = wake
            if (w == null || byClass < w) wake = byClass
            firm = true
        }

        // The gym sets the wake only on a class day and only at an hour he really rises for; on a day with no class it is
        // an offer, never a reason to be up early (2026-10-28: no classes, yet "up at 05:40 for the 06:00 gym").
        val gymStart = routine.gymStart
        if (
            gymStart != null &&
            firstClass != null &&
            day.dayOfWeek in routine.gymDays &&
            keeps(gymStart.minusMinutes(20), usual) &&
            gymWindow(routine, slots, day, zone, usual)?.first == gymStart
        ) {
            val byGym = gymStart.minusMinutes(20)
            val w = wake
            wake = if (w == null) byGym else minOf(w, byGym)
            firm = true
        }

        return wake?.let { maxOf(it, LocalTime.of(5, 0)) to firm }
    }

    /** How far before his real mornings a stated time may still set the wake. */
    const val EARLY_SLACK_MINUTES = 45L

    /** Whether [time] is a wake he keeps: no real mornings yet, or no more than [EARLY_SLACK_MINUTES] before them. */
    fun keeps(time: LocalTime, usual: LocalTime?): Boolean = usual == null || !time.isBefore(usual.minusMinutes(EARLY_SLACK_MINUTES))

    /** A commitment starting this late does not set the morning's wake. */
    private val LATEST_SETTING_START: LocalTime = LocalTime.of(13, 0)

    fun wakeTime(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        alarm: LocalTime? = null,
        usual: LocalTime? = null,
    ): LocalTime? = wakeOf(routine, slots, day, zone, alarm, usual)?.first

    /**
     * Why [day]'s wake is what it is, in his words, worked out by the same rules as [wakeTime]
     * (repair notes M2 "decision provenance", 2026-10-08): "your alarm", "COSC 451 at 07:00",
     * "the 06:00 gym", "Saturday mornings are yours", "when you usually get up".
     */
    fun wakeReason(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        alarm: LocalTime? = null,
        usual: LocalTime? = null,
    ): String? {
        val wake = wakeTime(routine, slots, day, zone, alarm, usual) ?: return null
        if (alarm != null) return "your alarm"
        val gymStart = routine.gymStart
        if (gymStart != null && day.dayOfWeek in routine.gymDays && gymWindow(routine, slots, day, zone, usual)?.first == gymStart && wake == maxOf(gymStart.minusMinutes(20), LocalTime.of(5, 0))) {
            return "the %02d:%02d gym".format(gymStart.hour, gymStart.minute)
        }
        classes(routine.withWeekly(slots), day, zone).firstOrNull()?.let { c ->
            if (wake == maxOf(c.start.minusMinutes(CLASS_PREP_MINUTES), LocalTime.of(5, 0))) return "${c.code} at %02d:%02d".format(c.start.hour, c.start.minute)
        }
        val earliest = routine.dayRules[day.dayOfWeek]?.earliestWake
        if (earliest != null && wake == earliest) return "${day.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }} mornings are yours — not before %02d:%02d".format(earliest.hour, earliest.minute)
        if (routine.wakeTarget != null && wake == routine.wakeTarget) return "your wake time"
        return if (usual != null && wake == usual) "your usual morning" else "nothing early"
    }

    /** Whether something real sets [day]'s wake — his alarm, a stated time, a class, the gym — so a late start is worth a nudge. */
    fun wakeFirm(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        alarm: LocalTime? = null,
    ): Boolean = wakeOf(routine, slots, day, zone, alarm, null)?.second == true

    /** A reminder that is a morning alarm clock: "Wake up", "wake me at 6", "amka". */
    private val WAKE_WORDS = Regex("""^\s*(wake|amka|alarm)\b""", RegexOption.IGNORE_CASE)

    /** His own wake alarms by day — the earliest morning one each day (a 14:00 "wake up" is a nap, not a morning). */
    fun wakeAlarms(reminders: List<ReminderEventEntity>, zone: ZoneId): Map<LocalDate, LocalTime> =
        reminders
            .filter { (it.kind == "reminder" || it.kind == "clock") && WAKE_WORDS.containsMatchIn(it.title) }
            .map { java.time.Instant.ofEpochMilli(it.fireAt).atZone(zone) to it.kind }
            .filter { it.first.toLocalTime() in LocalTime.of(3, 0)..LocalTime.of(12, 0) }
            .groupBy { it.first.toLocalDate() }
            // A wake he set through Skye is his word for that morning and outranks a Clock alarm (2026-10-30).
            .mapValues { (_, all) -> (all.filter { it.second == "reminder" }.ifEmpty { all }).minOf { it.first.toLocalTime() } }

    fun gymWindow(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        /** When he really gets up: a stated gym hour he would have to rise well before it for moves after it. */
        usual: LocalTime? = null,
    ): Pair<LocalTime, LocalTime>? {
        if (!routine.enabled || day.dayOfWeek !in routine.gymDays) return null
        if (routine.dayRules[day.dayOfWeek]?.noGym == true) return null

        // The gym's own hours that day, when he gave them ("Saturdays 9 till 1"): never before it opens.
        val open = routine.gymOpen[day.dayOfWeek]
        // A day with no class trains when he usually does; a class day keeps the plan around the class.
        val freeDay = classes(routine.withWeekly(slots), day, zone).isEmpty()
        val stated = if (freeDay) routine.gymLearned ?: routine.gymStart else routine.gymStart
        // An hour he never rises for (2026-10-28: a 06:00 gym every weekday, a 05:40 alarm he has never kept): half an
        // hour after his real morning instead.
        val wanted = stated?.let { if (keeps(it.minusMinutes(20), usual) || usual == null) it else usual.plusMinutes(30) }
        val start = wanted?.let { s -> if (open != null && s < open.first) open.first else s } ?: return null
        val minutes = routine.gymMinutes ?: return null
        // An hour outside the gym's own hours moves into them (2026-11-15: a 17:00 start on a
        // Saturday open 9–13 had dropped the day entirely): never before opening, done by closing.
        val fits = if (open != null && start.plusMinutes(minutes.toLong()) > open.second) maxOf(open.first, open.second.minusMinutes(minutes.toLong())) else start
        val early = fits to fits.plusMinutes(minutes.toLong())
        val closes = open?.second ?: LocalTime.of(12, 0)

        val busy = classes(routine.withWeekly(slots), day, zone)
        val firstClass = busy.firstOrNull() ?: return early.takeIf { open == null || it.second <= open.second }

        if (firstClass.start >= early.second.plusMinutes(90) && (open == null || early.second <= open.second)) return early

        val after = maxOf(firstClass.end.plusMinutes(15), open?.first ?: LocalTime.MIN)
        val end = after.plusMinutes(minutes.toLong())
        val nextClass = busy.getOrNull(1)

        if ((nextClass == null || nextClass.start >= end.plusMinutes(30)) && end <= closes) return after to end
        // Right after the first class is taken (2026-11-03: a class announced over the gym's slot took the gym off the day):
        // the first free hour after any class, half an hour clear of the next, by the gym's closing or 20:00.
        val latest = open?.second ?: LocalTime.of(20, 0)
        return busy.asSequence()
            .map { maxOf(it.end.plusMinutes(15), open?.first ?: LocalTime.MIN) }
            .map { s -> s to s.plusMinutes(minutes.toLong()) }
            .firstOrNull { (s, e) -> e <= latest && busy.none { c -> c.start < e.plusMinutes(30) && c.end > s } }
    }

    fun revisionWindow(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        taken: List<Pair<LocalTime, LocalTime>>,
        /** When he actually revises (learned); used when that time is free for an hour or more. */
        preferred: LocalTime? = null,
        /** A test that day: revision for it belongs before it. */
        before: LocalTime? = null,
    ): Pair<LocalTime, LocalTime>? {
        if (!routine.enabled) return null
        val revisionMinutes = routine.revisionMinutes ?: return null
        if (revisionMinutes <= 0) return null

        // A protected evening ends study early (Saturday night is his).
        val until = routine.dayRules[day.dayOfWeek]?.studyUntil?.let { minOf(it, LocalTime.of(21, 0)) } ?: LocalTime.of(21, 0)
        val bounds = LocalTime.of(9, 0) to until
        // A weekly commitment (church, Rotaract) holds half an hour after it too: he has to get back.
        val weeklyBack = routine.weekly.filter { it.day == day.dayOfWeek }.map { it.start to minOf(it.end.plusMinutes(WEEKLY_AFTER_MINUTES), LocalTime.of(23, 59)) }
        val blocks =
            (classes(routine.withWeekly(slots), day, zone).map { it.start to it.end } + weeklyBack + taken)
                .filter { it.second > bounds.first && it.first < bounds.second }
                .sortedBy { it.first }

        var cursor = bounds.first
        val free = mutableListOf<Pair<LocalTime, LocalTime>>()
        for (block in blocks + listOf(bounds.second to bounds.second)) {
            val gap = maxOf(cursor, bounds.first) to minOf(block.first, bounds.second)
            if (gap.second > gap.first) free += gap
            if (block.second > cursor) cursor = block.second
        }
        fun minutes(w: Pair<LocalTime, LocalTime>) = java.time.Duration.between(w.first, w.second).toMinutes()

        // Where he really revises, if that time is free for a sitting (2026-09-24, §5.5/§6).
        preferred?.let { at ->
            free.firstOrNull { !at.isBefore(it.first) && at.isBefore(it.second) }
                ?.let { gap -> at to gap.second }
                ?.takeIf { minutes(it) >= 60 }
                ?.let { return at to minOf(it.second, at.plusMinutes(revisionMinutes.toLong())) }
        }

        // Otherwise the best stretch, not the first or merely the longest (repair notes M2): a sitting
        // that fits whole beats a longer gap that does not; the late evening counts against.
        val window = free.filter { minutes(it) >= 60 }.maxByOrNull { slotScore(it, revisionMinutes) + (if (before != null && it.first < before) 0.5 else 0.0) } ?: return null
        return window.first to
            minOf(window.second, window.first.plusMinutes(revisionMinutes.toLong()))
    }

    /** Half an hour after a weekly block before anything is planned: getting back from church is not revision time. */
    const val WEEKLY_AFTER_MINUTES = 30L

    /** How good a free stretch is for a revision sitting of [want] minutes. */
    private fun slotScore(w: Pair<LocalTime, LocalTime>, want: Int): Double {
        val length = java.time.Duration.between(w.first, w.second).toMinutes().toDouble()
        val fit = minOf(length / want, 1.0)
        val late = if (w.first >= LocalTime.of(20, 0)) 0.4 else if (w.first >= LocalTime.of(18, 30)) 0.15 else 0.0
        // Among stretches that fit whole, the longer one leaves room for a sitting that runs over.
        return fit - late + length / 6000.0
    }

    /**
     * Still up inside the night (2026-10-09, Brian at 00:03 with a 07:00 class: "I thought sleep was self
     * adjustable"): the wake a class or his alarm sets cannot move, so the night does — the sleep block
     * starts now, not at a bedtime already gone, and says what is left of it.
     */
    fun sleepNow(items: List<RoutineItem>, now: ZonedDateTime, awake: Boolean): List<RoutineItem> {
        if (!awake) return items
        return items.mapNotNull { item ->
            val end = item.end
            if (item.key != "sleep" || end == null || !now.isAfter(item.start) || !now.isBefore(end)) return@mapNotNull item
            // Up in the morning, the night is over: not "Sleep · 2h45 left" at 09:00 while he uses the phone
            // (2026-10-09 simulation, a Monday whose 13:00 class put the planned wake at 11:45).
            if (upForTheDay(now, awake)) return@mapNotNull null
            val start = now.withSecond(0).withNano(0)
            val left = java.time.Duration.between(start, end).toMinutes().toInt()
            // Short (2026-10-08: "it's wordy"): what is left, and the wake.
            item.copy(start = start, note = "${com.jarvis.app.brain.Costs.hm(left)} left · up at %02d:%02d".format(end.hour, end.minute))
        }
    }

    /**
     * From 05:00 his hand on the phone is a morning, not a late night (2026-10-09): up then, he is up for the
     * day, whatever wake was planned. Before it he is still up late, and the night starts when he stops.
     */
    val UP_FROM: LocalTime = LocalTime.of(5, 0)

    fun upForTheDay(now: ZonedDateTime, awake: Boolean): Boolean = awake && now.toLocalTime() >= UP_FROM && now.toLocalTime() < LocalTime.NOON

    /** The latest a night is planned to start when he has not set one: his rule is wake minus six hours (02:00 for an 08:00 alarm), but past 03:00 nobody is "going to bed". */
    val LATEST_BED: LocalTime = LocalTime.of(3, 0)

    /**
     * The minimum sleep to defend under any bedtime: seven hours (2026-10-19, Brian: "am 21 is 6 hours a day enough …
     * use healthy stuff"; the National Sleep Foundation's range for 18–25 is 7–9 h). Was six (2026-09-30).
     */
    const val MIN_SLEEP_MINUTES = 7 * 60L

    /**
     * Still up past bedtime: the morning moves (2026-10-08, Brian at 02:00: "we said minimal is 6 hours
     * of sleep … based on the day and the classes it should be adjustable, but even now I'm still asked
     * to wake up at 5:45" — on a Thursday with no class). When he is awake after this night's bedtime
     * and before its wake, the free-morning wake ([usual]) becomes at least now + his need. A class or
     * his own alarm still sets the wake — that is not negotiable, it just makes a short night. Returns
     * the [usual] to plan with (unchanged when he is not up late).
     */
    fun lateUsual(
        routine: Routine,
        slots: List<CachedSlot>,
        now: ZonedDateTime,
        alarms: Map<LocalDate, LocalTime>,
        usual: LocalTime?,
        awake: Boolean,
    ): LocalTime? {
        if (!routine.enabled || !awake || upForTheDay(now, awake)) return usual
        val zone = now.zone
        val today = now.toLocalDate()
        val night = nightOf(now.toLocalDateTime(), wakeTime(routine, slots, today, zone, alarms[today], usual))
        val wakeDate = night.plusDays(1)
        val planned = wakeTime(routine, slots, wakeDate, zone, alarms[wakeDate], usual) ?: return usual
        val bed = bedtime(routine, slots, night, zone, alarms, usual) ?: return usual
        val bedAt = (if (bed < LocalTime.NOON) night.plusDays(1) else night).atTime(bed).atZone(zone)
        val wakeAt = wakeDate.atTime(planned).atZone(zone)
        if (!now.isAfter(bedAt) || !now.isBefore(wakeAt)) return usual
        val need = maxOf(MIN_SLEEP_MINUTES, routine.sleepHours?.let { (it * 60).toLong() } ?: MIN_SLEEP_MINUTES)
        val enough = now.plusMinutes(need)
        // Past noon is the afternoon, not a morning: the latest a free morning moves to.
        val latest = if (enough.toLocalDate() == wakeDate) minOf(enough.toLocalTime(), LocalTime.of(11, 30)) else LocalTime.of(11, 30)
        return maxOf(usual ?: planned, latest)
    }

    /**
     * When to be asleep tonight, worked back from tomorrow's wake — never a fixed time (Brian,
     * 2026-09-30: "minimal six hours based on my schedule, but it's not fixed").
     *
     * Tomorrow's wake is his alarm, else his first class, else his real mornings ([wakeTime]);
     * the need is six hours, or the length he asked for when longer. A bedtime he keeps stands
     * while it still leaves that much — before an early class it gives way to hold the six.
     *
     * History: the `needed in 12:00..latest` guard silently fell through to the fixed `latest` for
     * any after-midnight bedtime (his ~00:50); then honouring a 7.5 h target against a wake pulled
     * to 05:40 by a gym he had stopped going to gave 22:10, and at 23:57 Jarvis told him he was
     * "107 min" late for it (2026-10-01).
     */
    fun bedtime(
        routine: Routine,
        slots: List<CachedSlot>,
        tonight: LocalDate,
        zone: ZoneId,
        alarms: Map<LocalDate, LocalTime> = emptyMap(),
        usual: LocalTime? = null,
    ): LocalTime? {
        if (!routine.enabled) return null
        val tomorrow = tonight.plusDays(1)
        val wake = wakeTime(routine, slots, tomorrow, zone, alarms[tomorrow], usual)
            ?: return routine.bedtimeLatest

        val need = maxOf(MIN_SLEEP_MINUTES, routine.sleepHours?.let { (it * 60).toLong() } ?: MIN_SLEEP_MINUTES)
        val fromSchedule = wake.minusMinutes(need)
        // Wake minus six hours is his rule (2026-10-01), but before a 13:00 class with no alarm it planned
        // a 05:45 "Sleep" (2026-10-09 simulation). Without a latest of his
        // own, the night starts by [LATEST_BED] (03:00) whenever that still leaves the hours he needs.
        val latest = routine.bedtimeLatest ?: LATEST_BED
        return if (sleepMinutes(latest, wake) >= need) latest else fromSchedule
    }

    /** How long before bedtime the evening winds down, when he gave no time of his own. */
    const val WIND_DOWN_MINUTES = 60L

    /** When the evening winds down: the time he gave, else an hour before tonight's [bedtime] (2026-10-01). */
    fun windDown(routine: Routine, bedtime: LocalTime?): LocalTime? =
        if (!routine.enabled) null else routine.windDown ?: bedtime?.minusMinutes(WIND_DOWN_MINUTES)

    /**
     * [t] falls in the stretch from [from] to [until], across midnight when [from] is the later
     * clock time. Every "is it evening / is it night yet" check goes through this: a wind-down at
     * 01:00 read as `t >= 01:00` is "winding down" all afternoon.
     */
    fun inWindow(t: LocalTime, from: LocalTime, until: LocalTime): Boolean =
        if (from > until) t >= from || t < until else t >= from && t < until

    /**
     * The night [now] belongs to, by the evening it began: until this morning's [wake] it is still last
     * night (a 02:00 bedtime for an 08:00 alarm holds at 04:03), from then on tonight's. With no wake
     * known, 04:00 divides them.
     */
    fun nightOf(now: java.time.LocalDateTime, wake: LocalTime?): LocalDate =
        if (now.toLocalTime() < (wake ?: LocalTime.of(4, 0))) now.toLocalDate().minusDays(1) else now.toLocalDate()

    /** Minutes of sleep a [bed] time gives before [wake], counting across midnight. */
    private fun sleepMinutes(bed: LocalTime, wake: LocalTime): Long =
        java.time.Duration.between(bed, wake).toMinutes().let { if (it <= 0) it + 24 * 60 else it }

    /**
     * His weekly block, posted in a chat as this week's event (2026-10-14: Rotaract, Wed 19–21, and the Rotaract
     * club's "Weekly Fellowship", Wed 19:00 at BSR 302, showed on TODAY as a clash between two things — they are
     * one). An event on [day] starting within an hour of the block, whose chat or title names the block, is the
     * block: it carries the room, so the block steps aside.
     */
    internal fun postedAs(b: WeeklyBlock, slots: List<CachedSlot>, day: LocalDate): Boolean {
        val name = Regex("""\b${Regex.escape(b.name)}\b""", RegexOption.IGNORE_CASE)
        return slots.any { s ->
            s.id.startsWith("event:") && s.weekday == day.dayOfWeek.value - 1 &&
                runCatching { kotlin.math.abs(java.time.Duration.between(b.start, LocalTime.parse(s.startTime)).toMinutes()) <= 60 }.getOrDefault(false) &&
                (name.containsMatchIn(s.courseTitle) || name.containsMatchIn(s.courseCode))
        }
    }

    /**
     * The day, laid out around the classes. [focus] names what revision is
     * for ("COSC 451 — CAT 1 in 12 days"); [choreDoneOn] is when each chore
     * was last done, so one due every seven days and done on Thursday is
     * not planned again on Saturday.
     */
    fun day(
        routine: Routine,
        slots: List<CachedSlot>,
        day: LocalDate,
        zone: ZoneId,
        focus: String? = null,
        choreDoneOn: Map<String, LocalDate> = emptyMap(),
        gymDoneDates: Set<LocalDate> = emptySet(),
        today: LocalDate = day,
        assessments: List<Pair<java.time.LocalDateTime, String>> = emptyList(),
        busyExtra: List<Pair<LocalTime, LocalTime>> = emptyList(),
        revisionAt: LocalTime? = null,
        alarms: Map<LocalDate, LocalTime> = emptyMap(),
        usualWake: LocalTime? = null,
        lateWake: Pair<LocalDate, LocalTime>? = null,
    ): List<RoutineItem> {
        if (!routine.enabled) return emptyList()
        fun usualOn(date: LocalDate) = lateWake?.takeIf { it.first == date }?.second ?: usualWake

        fun at(time: LocalTime) = day.atTime(time).atZone(zone)

        val items = mutableListOf<RoutineItem>()
        val busy = classes(routine.withWeekly(slots), day, zone)
        // His weekly commitments, on their day: fixed, like a class — unless the club posted it as this week's event.
        for (b in routine.weekly.filter { it.day == day.dayOfWeek && !postedAs(it, slots, day) }) {
            items += RoutineItem(key = "weekly:${b.name}", title = b.name, start = at(b.start), end = at(b.end), place = b.place, note = "every ${b.day.name.lowercase().replaceFirstChar { it.uppercase() }}")
        }
        val wake = wakeTime(routine, slots, day, zone, alarms[day], usualOn(day))
        val gym = gymWindow(routine, slots, day, zone, usualOn(day))
        val picked = workoutOn(routine, day, gymDoneDates, today)
        val workout = picked?.first
        val carried = picked?.second == true
        val gymTitle = workout?.let { "Gym — " + it.name } ?: "Gym"

        gym?.let { window ->
            val afterClass = busy.firstOrNull()?.takeIf { window.first > it.start }
            items +=
                RoutineItem(
                    key = "gym",
                    title = gymTitle,
                    start = at(window.first),
                    end = at(window.second),
                    place = routine.places["gym"],
                    note =
                        listOfNotNull(
                            if (carried) "moved off a missed day" else null,
                            afterClass?.let { "after " + it.code },
                            // Decision provenance: the learned hour, said as the reason it is there.
                            routine.gymLearned?.takeIf { it == window.first && busy.isEmpty() }?.let { "no class today — when you usually train" },
                        ).joinToString(" · ").ifBlank { null },
                    exercises = workout?.exercises ?: emptyList(),
                    carried = carried,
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
            // Not inside the gym block (2026-10-27: breakfast at 06:30 sat in the 06:00–07:00 gym): after it, with 15 minutes
            // to change, unless that runs into the first class — then before it, if there is room after waking.
            gym?.let { (gs, ge) ->
                if (breakfast.plusMinutes(20) > gs && breakfast < ge) {
                    val after = ge.plusMinutes(15)
                    val before = gs.minusMinutes(30)
                    val first = busy.firstOrNull()?.start
                    breakfast = if (first == null || after.plusMinutes(20) <= first) after else if (before >= wake.plusMinutes(15)) before else after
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

        // The assessment itself is busy (two hours from its start), and so is any
        // timed thing that is not a class — an online class, a form closing.
        val sitting =
            assessments.filter { it.first.toLocalDate() == day && it.first.toLocalTime() != UNTIMED }.map { it.first.toLocalTime() to minOf(it.first.toLocalTime().plusHours(2), LocalTime.of(23, 59)) }
        val taken =
            listOfNotNull(
                gym,
                breakfastDelay?.let { delay ->
                    wake?.let { it to it.plusMinutes(delay.toLong()) }
                },
                supper?.let { it to it.plusMinutes(60) },
            ) + sitting + busyExtra

        // Free time is a plan too (repair notes M2): revision only when there is something to revise for —
        // an assessment in the next three weeks, open coursework, or his own habit of revising.
        val reason = focus != null || revisionAt != null || assessments.any { !it.first.toLocalDate().isBefore(day) && it.first.toLocalDate().isBefore(day.plusDays(22)) }
        val testToday = assessments.filter { it.first.toLocalDate() == day && it.first.toLocalTime() != UNTIMED }.minOfOrNull { it.first.toLocalTime() }
        val revision = if (reason) revisionWindow(routine, slots, day, zone, taken, revisionAt, before = testToday) else null
        revision?.let {
            // What this block is for: the nearest assessment still ahead of it,
            // said relative to *this* day.
            val blockEnd = day.atTime(it.second)
            val ahead =
                assessments
                    .filter { (whenAt, _) -> whenAt.isAfter(blockEnd) && whenAt.toLocalDate().isBefore(day.plusDays(22)) }
                    .minByOrNull { it.first }
                    ?.let { (whenAt, label) -> "$label ${relativeDay(day, whenAt.toLocalDate())}" }
            val purpose = if (assessments.isNotEmpty()) ahead else focus
            items += RoutineItem(
                key = "revision",
                title = if (purpose == null) "Revision" else "Revision — $purpose",
                start = at(it.first),
                end = at(it.second),
                place = routine.places["revision"],
                // Why this slot, decided here (repair notes M2): his habit, the test it must come before, the protected evening, or the best stretch left.
                note =
                    when {
                        revisionAt != null && it.first == revisionAt -> "when you usually revise"
                        testToday != null && it.second <= testToday -> "before the %02d:%02d test".format(testToday.hour, testToday.minute)
                        else -> routine.dayRules[day.dayOfWeek]?.studyUntil?.let { u -> "the best free stretch — the evening after %02d:%02d is yours".format(u.hour, u.minute) } ?: "the best free stretch left today"
                    },
            )
        }

        // Chores: on the day he named (else Saturday), in the first free hour
        // after nine, unless it was done recently enough.
        val busyBlocks = (classes(routine.withWeekly(slots), day, zone).map { it.start to it.end } + taken + listOfNotNull(revision)).toMutableList()
        for (chore in routine.chores) {
            val wanted = chore.day ?: DayOfWeek.SATURDAY
            if (day.dayOfWeek != wanted) continue
            val lastDone = choreDoneOn[chore.name]
            if (lastDone != null && !lastDone.plusDays((chore.everyDays - 1).toLong()).isBefore(day)) continue
            val window = freeWindow(busyBlocks, LocalTime.of(9, 0), LocalTime.of(20, 0), chore.minutes) ?: continue
            busyBlocks += window
            items += RoutineItem(
                key = "chore:" + chore.name,
                title = chore.name,
                start = at(window.first),
                end = at(window.second),
                place = null,
                note = "every ${chore.everyDays} days",
            )
        }

        // His habits (a movie every night ~22:00): at their time when free, else the nearest free time within
        // two hours, else not today — said, never squeezed on top of something.
        for (h in routine.habits.filter { it.on(day.dayOfWeek) }) {
            val want = h.at to h.at.plusMinutes(h.minutes.toLong())
            val clash = { w: Pair<LocalTime, LocalTime> -> busyBlocks.any { it.first < w.second && w.first < it.second } }
            val slot =
                if (!clash(want) && want.second > want.first) want
                else (1..8).asSequence().flatMap { k -> sequenceOf(-15L * k, 15L * k) }
                    .map { d -> h.at.plusMinutes(d).let { s -> s to s.plusMinutes(h.minutes.toLong()) } }
                    .firstOrNull { w -> w.second > w.first && !clash(w) }
            slot ?: continue
            busyBlocks += slot
            items += RoutineItem(key = h.key, title = h.name, start = at(slot.first), end = at(slot.second), place = null, note = if (slot.first == h.at) "every ${if (h.days.isEmpty()) "day" else h.days.sortedBy { it.value }.joinToString("/") { it.name.take(3).lowercase() }}" else "moved from ${h.at} — that time was taken")
        }

        // The night sits on the clock it happens at: a wind-down or a bedtime after midnight belongs to
        // the next date (2026-10-01: "Sleep 00:50" was filed under the same morning — already past — so
        // the screen dropped it and led with tomorrow's gym instead of sleep, then wake).
        fun atNight(time: LocalTime) = (if (time < LocalTime.NOON) day.plusDays(1) else day).atTime(time).atZone(zone)
        val tonight = bedtime(routine, slots, day, zone, alarms, usualOn(day.plusDays(1)))

        // A wind-down he set is a step on the timeline; the derived one (an hour before bedtime) only
        // colours the evening — the next thing he sees at night is sleep, then the wake (2026-10-01).
        routine.windDown?.let {
            items += RoutineItem(
                key = "wind_down",
                title = "Wind down",
                start = atNight(it),
                end = null,
                place = null,
                note = "phone down, tomorrow ready",
            )
        }

        tonight?.let { bedtime ->
            val nextWake = wakeTime(routine, slots, day.plusDays(1), zone, alarms[day.plusDays(1)], usualOn(day.plusDays(1)))
            val start = atNight(bedtime)
            // The hours it gives him, said with it (2026-09-28: "show me the hours I should sleep").
            val hours = nextWake?.let { w -> sleepMinutes(bedtime, w).toInt() }
            items += RoutineItem(
                key = "sleep",
                title = "Sleep",
                start = start,
                // It lasts until he is up, so the screen can say "Sleep, until 08:00" while he is in it.
                end = nextWake?.let { w -> day.plusDays(1).atTime(w).atZone(zone) }?.takeIf { it.isAfter(start) },
                place = routine.places["sleep"],
                note =
                    nextWake?.let { w ->
                        val why = wakeReason(routine, slots, day.plusDays(1), zone, alarms[day.plusDays(1)], usualOn(day.plusDays(1)))
                        listOfNotNull(hours?.let { com.jarvis.app.brain.Costs.hm(it) + " of sleep" }, "up at $w" + (why?.let { " ($it)" } ?: "")).joinToString(" · ")
                    },
            )
        }

        return items.sortedBy { it.start }
    }

    /**
     * The workout for [date], carried forward. With a [Routine.gymCycle] the
     * pointer advances only when a session was actually done, so a Monday
     * missed puts Monday's session on the next gym day and "each twice a
     * week" survives a slip. Returns the workout and whether it was carried
     * (differs from the calendar-scheduled one). Falls back to [gymSplit].
     */
    fun workoutOn(routine: Routine, date: LocalDate, doneDates: Set<LocalDate>, today: LocalDate): Pair<Workout, Boolean>? {
        val cycle = routine.gymCycle
        if (cycle.isEmpty()) return routine.gymSplit[date.dayOfWeek]?.let { it to false }
        if (date.dayOfWeek !in routine.gymDays) return null
        val monday = date.with(DayOfWeek.MONDAY)
        val gymDates = (0L..6L).map { monday.plusDays(it) }.filter { it.dayOfWeek in routine.gymDays }
        var pointer = 0
        for ((index, d) in gymDates.withIndex()) {
            if (d == date) {
                val scheduled = cycle[index % cycle.size]
                val actual = cycle[pointer % cycle.size]
                return actual to (actual.name != scheduled.name)
            }
            // Only days strictly before today can be "missed"; today and future
            // are assumed done, so the projection rotates normally past today.
            val done = if (d.isBefore(today)) d in doneDates else true
            if (done) pointer++
        }
        return null
    }

    /** "(today)", "(tomorrow)", "(in 3 days)" — from the day the block is on, not from now. */
    fun relativeDay(from: LocalDate, to: LocalDate): String {
        val days = java.time.temporal.ChronoUnit.DAYS.between(from, to)
        return when (days) {
            0L -> "today"
            1L -> "tomorrow"
            else -> "in $days days"
        }.let { "($it)" }
    }

    /** The first gap of at least [minutes] between [from] and [until] that [blocks] leave. */
    fun freeWindow(blocks: List<Pair<LocalTime, LocalTime>>, from: LocalTime, until: LocalTime, minutes: Int): Pair<LocalTime, LocalTime>? {
        var cursor = from
        for (block in blocks.filter { it.second > from && it.first < until }.sortedBy { it.first } + listOf(until to until)) {
            if (java.time.Duration.between(cursor, block.first).toMinutes() >= minutes) return cursor to cursor.plusMinutes(minutes.toLong())
            if (block.second > cursor) cursor = block.second
        }
        return null
    }
}
