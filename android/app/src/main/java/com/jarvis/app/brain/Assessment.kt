package com.jarvis.app.brain

import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * The "understand" step of the loop (2026-09-22): fuse the raw signals into a
 * read on what is actually happening — movement, sleep, activity, availability
 * — never from a single signal, and never as bare fact. Every read carries its
 * [Provenance] (was it OBSERVED, INFERRED, or PREDICTED), a confidence, and the
 * evidence behind it, so nothing silently becomes truth.
 *
 * This does NOT re-derive class state or place; it consumes what the rest of
 * the context already established (the one source of truth) and layers a read
 * on top. Pure Kotlin — every threshold is pinned on the JVM.
 */

/** Where a read came from. Fact vs. guess vs. forecast, made explicit. */
enum class Provenance { OBSERVED, INFERRED, PREDICTED }

/**
 * One read of something, with how sure Jarvis is and why. [at] is when the
 * evidence behind it was measured (not when it was read), and [samples] how
 * many observations it rests on, where it rests on a count at all.
 */
data class Assessed<T>(
    val value: T,
    val confidence: Double,
    val basis: Provenance,
    val why: List<String> = emptyList(),
    val at: Long? = null,
    val samples: Int? = null,
)

enum class Movement { STATIONARY, WALKING, VEHICLE, EXERCISE, UNKNOWN }

enum class SleepState { AWAKE, WAKE_CANDIDATE, SLEEP_CANDIDATE, ASLEEP }

enum class Activity { IN_CLASS, TRAVELLING, EXERCISING, STUDYING, RESTING, SLEEPING, UNKNOWN }

/** Whether Jarvis should feel free to interrupt right now. */
/**
 * [UNKNOWN] (2026-10-07): Jarvis cannot read what he is doing. It used to be AVAILABLE, and the
 * planner took "no idea" for "free" — at church, with no class state, he read as free to revise.
 */
enum class Availability { AVAILABLE, OCCUPIED, DO_NOT_DISTURB, UNKNOWN }

/** The read on the current moment — the fused "what is happening". */
data class Assessment(
    val movement: Assessed<Movement>,
    val sleep: Assessed<SleepState>,
    val activity: Assessed<Activity>,
    val availability: Assessed<Availability>,
) {
    val asleep: Boolean get() = sleep.value == SleepState.ASLEEP
    val occupied: Boolean get() = availability.value != Availability.AVAILABLE

    companion object {
        fun unknown(): Assessment =
            Assessment(
                movement = Assessed(Movement.UNKNOWN, 0.0, Provenance.INFERRED),
                sleep = Assessed(SleepState.AWAKE, 0.0, Provenance.INFERRED),
                activity = Assessed(Activity.UNKNOWN, 0.0, Provenance.INFERRED),
                availability = Assessed(Availability.AVAILABLE, 0.0, Provenance.INFERRED),
            )
    }
}

/** The signals the assessment fuses — pulled from the one context, kept explicit so it is testable. */
data class Perception(
    val now: ZonedDateTime,
    val place: String?,
    /** When the place last changed (a PLACE_CHANGED event), never its last confirmation: that is every tick. */
    val placeAt: Long?,
    val screenOn: Boolean?,
    val lastInteractiveAt: Long?,
    val screenOnMinutes: Int?,
    val charging: Boolean?,
    /** A watch reading is available at all (either witness). */
    val watchConnected: Boolean,
    val heartRate: Int?,
    /** When [heartRate] was *measured* — a stale pulse is not a current one. */
    val heartRateAt: Long?,
    val classState: ClassState?,
    val gymActive: Boolean,
    val gymConfirmed: Boolean,
    val revisionLive: Boolean,
    val wake: LocalTime?,
    val bedtime: LocalTime?,
    val windDown: LocalTime?,
    /** Movement observed by Activity Recognition, when Play Services provides it. */
    val observedMotion: Movement? = null,
    /** When that transition was received — the state holds from then until the next one. */
    val observedMotionAt: Long? = null,
    /** A weekly commitment the clock is inside, or one he is still at after it ended ("Church occupies this period"). */
    val commitment: String? = null,
)

object Assessor {
    /** A heart rate at or above this reads as exertion; below the resting mark reads as rest. */
    private const val EXERTION_HR = 110
    private const val RESTING_HR = 62
    private const val WATCH_FRESH_MS = 20 * 60_000L
    private const val PLACE_FRESH_MS = 12 * 60_000L

    fun assess(p: Perception): Assessment {
        val nowMs = p.now.toInstant().toEpochMilli()
        val t = p.now.toLocalTime()
        val idleMin = p.lastInteractiveAt?.let { (nowMs - it) / 60_000L }
        val night = p.bedtime != null && p.wake != null && RoutineEngine.inNight(t, p.bedtime, p.wake)
        val atRest = p.place == "HOME" || p.place == "HOSTEL"
        val hrFresh = p.watchConnected && p.heartRate != null && p.heartRateAt != null && nowMs - p.heartRateAt in 0..WATCH_FRESH_MS

        val movement = movement(p, nowMs, hrFresh, idleMin)
        val sleep = sleep(p, t, night, atRest, idleMin, movement, hrFresh)
        val activity = activity(p, movement, sleep, night)
        val availability = availability(activity, sleep, p.commitment, atRest)
        return Assessment(movement, sleep, activity, availability)
    }

    private fun movement(p: Perception, nowMs: Long, hrFresh: Boolean, idleMin: Long?): Assessed<Movement> {
        // Exercise: the gym block is running and either confirmed or the heart rate is up.
        // (Gym wins over Activity Recognition — lifting reads as "still".)
        if (p.gymActive && p.gymConfirmed) {
            return Assessed(Movement.EXERCISE, 0.85, Provenance.OBSERVED, listOf("gym session confirmed"))
        }
        // Real motion from Activity Recognition — the observed truth. The API reports
        // transitions, so a state holds until the next one: "still since 14:00" is
        // still at 17:00. It used to be believed for ten minutes only, which threw
        // away every long stillness. Each kind is capped (a walk does not last four
        // hours), and belief fades toward the cap, in case the updates stopped.
        if (p.observedMotion != null && p.observedMotionAt != null) {
            val age = nowMs - p.observedMotionAt
            val hold = MotionHold.holdMs(p.observedMotion)
            // A place change after the transition is newer evidence: he arrived, or moved on.
            val superseded = p.placeAt != null && p.placeAt > p.observedMotionAt + 60_000L
            if (age in 0..hold && !superseded) {
                val confidence = 0.9 - 0.25 * (age.toDouble() / hold)
                return Assessed(
                    p.observedMotion, confidence, Provenance.OBSERVED,
                    listOf("activity recognition: ${p.observedMotion.name.lowercase()} for ${age / 60_000L} min"),
                    at = p.observedMotionAt,
                )
            }
        }
        if (p.gymActive && hrFresh && (p.heartRate ?: 0) >= EXERTION_HR) {
            return Assessed(Movement.EXERCISE, 0.7, Provenance.INFERRED, listOf("gym block, heart rate ${p.heartRate}"))
        }
        // Vehicle: heading to a class, or the place just changed and the screen is off.
        if (p.classState == ClassState.TRAVELLING) {
            return Assessed(Movement.VEHICLE, 0.6, Provenance.INFERRED, listOf("travelling to class"))
        }
        val placeFresh = p.placeAt != null && nowMs - p.placeAt <= PLACE_FRESH_MS
        if (placeFresh && p.screenOn != true) {
            return Assessed(Movement.VEHICLE, 0.4, Provenance.INFERRED, listOf("place changed in the last few minutes"))
        }
        // Stationary: recently on the phone, no place change.
        if (idleMin != null && idleMin < 10) {
            return Assessed(Movement.STATIONARY, 0.55, Provenance.INFERRED, listOf("using the phone, not moving"))
        }
        if (idleMin != null && idleMin >= 45) {
            return Assessed(Movement.STATIONARY, 0.45, Provenance.INFERRED, listOf("still for ${idleMin}m"))
        }
        return Assessed(Movement.UNKNOWN, 0.25, Provenance.INFERRED, emptyList())
    }

    private fun sleep(
        p: Perception,
        t: LocalTime,
        night: Boolean,
        atRest: Boolean,
        idleMin: Long?,
        movement: Assessed<Movement>,
        hrFresh: Boolean,
    ): Assessed<SleepState> {
        val why = mutableListOf<String>()
        var forSleep = 0.0
        var against = 0.0

        if (night) { forSleep += 0.30; why += "in the night window" }
        when {
            idleMin != null && idleMin >= 60 -> { forSleep += 0.30; why += "no phone for ${idleMin}m" }
            idleMin != null && idleMin >= 25 -> { forSleep += 0.15; why += "phone idle ${idleMin}m" }
        }
        if (atRest) { forSleep += 0.15; why += "at ${p.place?.lowercase()}" }
        if (p.charging == true) { forSleep += 0.10; why += "on charge" }
        if (movement.value == Movement.STATIONARY || movement.value == Movement.UNKNOWN) forSleep += 0.05
        if (hrFresh && (p.heartRate ?: 999) < RESTING_HR) { forSleep += 0.15; why += "resting heart rate" }

        // Evidence against — this is what stops "screen off = asleep".
        if (idleMin != null && idleMin < 12) { against += 0.6; why += "just used the phone" }
        if (movement.value == Movement.VEHICLE || movement.value == Movement.EXERCISE || movement.value == Movement.WALKING) {
            against += 0.8; why += "moving, not sleeping"
        }
        val committed = p.classState != null && p.classState in ACTIVE_CLASS
        if (committed) { against += 0.6; why += "a class is in play" }
        if (!night && t >= LocalTime.of(9, 0) && t < LocalTime.of(21, 0)) { against += 0.25; why += "daytime" }

        val score = (forSleep - against).coerceIn(0.0, 1.0)

        // Morning + just interacted after the night = waking, not sleeping.
        val morning = p.wake != null && t >= p.wake && t < p.wake.plusHours(2)
        if (morning && idleMin != null && idleMin < 12) {
            return Assessed(SleepState.WAKE_CANDIDATE, 0.55, Provenance.INFERRED, listOf("phone use just after the wake window"))
        }
        return when {
            against >= 0.6 -> Assessed(SleepState.AWAKE, (against).coerceAtMost(0.9), Provenance.INFERRED, why.take(3))
            score >= 0.7 && (idleMin ?: 0) >= 60 -> Assessed(SleepState.ASLEEP, score, Provenance.INFERRED, why.take(4))
            score >= 0.45 -> Assessed(SleepState.SLEEP_CANDIDATE, score, Provenance.INFERRED, why.take(4))
            else -> Assessed(SleepState.AWAKE, (1.0 - score).coerceIn(0.0, 0.6), Provenance.INFERRED, why.take(2))
        }
    }

    private fun activity(p: Perception, movement: Assessed<Movement>, sleep: Assessed<SleepState>, night: Boolean): Assessed<Activity> {
        p.classState?.let { cs ->
            if (cs == ClassState.IN_CLASS) {
                val onCampus = p.place != null && p.place.uppercase() in ScheduleEngine.ON_CAMPUS
                return Assessed(Activity.IN_CLASS, if (onCampus) 0.9 else 0.6, if (onCampus) Provenance.OBSERVED else Provenance.INFERRED,
                    listOf(if (onCampus) "in class, on campus" else "timetable says class"))
            }
            if (cs == ClassState.TRAVELLING) return Assessed(Activity.TRAVELLING, 0.6, Provenance.INFERRED, listOf("heading to class"))
        }
        if (movement.value == Movement.EXERCISE) {
            return Assessed(Activity.EXERCISING, movement.confidence, movement.basis, movement.why)
        }
        if (movement.value == Movement.VEHICLE) {
            return Assessed(Activity.TRAVELLING, movement.confidence, Provenance.INFERRED, movement.why)
        }
        if (sleep.value == SleepState.ASLEEP) return Assessed(Activity.SLEEPING, sleep.confidence, Provenance.INFERRED, sleep.why)
        if (StudyPlaces.isStudy(p.place)) {
            return Assessed(Activity.STUDYING, 0.65, Provenance.INFERRED, listOf("at ${StudyPlaces.said(p.place!!)}, one of his study places"))
        }
        if (p.revisionLive && p.place != null && p.place.uppercase() in ScheduleEngine.ON_CAMPUS) {
            return Assessed(Activity.STUDYING, 0.6, Provenance.INFERRED, listOf("revision window, at ${p.place.lowercase()}"))
        }
        if (sleep.value == SleepState.SLEEP_CANDIDATE) return Assessed(Activity.RESTING, sleep.confidence, Provenance.INFERRED, sleep.why)
        if ((p.place == "HOME" || p.place == "HOSTEL")) {
            // From wind-down until bedtime, across midnight (a 01:00 wind-down is not "all afternoon").
            val winding = p.windDown != null && (p.bedtime?.let { RoutineEngine.inNight(p.now.toLocalTime(), p.windDown, it) } ?: (p.now.toLocalTime() >= p.windDown))
            if (winding || night) return Assessed(Activity.RESTING, 0.5, Provenance.INFERRED, listOf("at ${p.place?.lowercase()}, evening"))
        }
        return Assessed(Activity.UNKNOWN, 0.2, Provenance.INFERRED, emptyList())
    }

    private fun availability(activity: Assessed<Activity>, sleep: Assessed<SleepState>, commitment: String?, atRest: Boolean): Assessed<Availability> {
        if (sleep.value == SleepState.ASLEEP) {
            return Assessed(Availability.DO_NOT_DISTURB, sleep.confidence, Provenance.INFERRED, listOf("looks asleep"))
        }
        return when (activity.value) {
            Activity.IN_CLASS, Activity.EXERCISING, Activity.TRAVELLING ->
                Assessed(Availability.OCCUPIED, activity.confidence, activity.basis, listOf(activity.value.name.lowercase().replace('_', ' ')))
            // His own commitment holds him even when no sensor can say what he is doing there.
            else ->
                if (commitment != null) Assessed(Availability.OCCUPIED, 0.7, Provenance.INFERRED, listOf(commitment))
                // At home, awake, nothing holding him: free. Anywhere else, not knowing is not free.
                else if (activity.value == Activity.UNKNOWN && !atRest) Assessed(Availability.UNKNOWN, 0.3, Provenance.INFERRED, listOf("no read on what he is doing"))
                else Assessed(Availability.AVAILABLE, 0.6, Provenance.INFERRED, emptyList())
        }
    }

    private val ACTIVE_CLASS = setOf(ClassState.PREPARE, ClassState.LEAVE_NOW, ClassState.RUNNING_LATE, ClassState.TRAVELLING, ClassState.ARRIVED, ClassState.IN_CLASS)
}

/**
 * How long an Activity Recognition transition is believed without a newer one.
 * Stillness lasts (a lecture, a night), so "still since 14:00" holds for hours;
 * motion is short-lived evidence — a missed "still" on arrival must not leave
 * him riding a matatu all evening — so a walk or a ride is doubted soon, and
 * the inferred read takes over.
 */
object MotionHold {
    fun holdMs(m: Movement): Long =
        when (m) {
            Movement.STATIONARY -> 4 * 60 * 60_000L
            Movement.WALKING -> 20 * 60_000L
            Movement.VEHICLE -> 30 * 60_000L
            Movement.EXERCISE -> 60 * 60_000L
            Movement.UNKNOWN -> 0L
        }
}
