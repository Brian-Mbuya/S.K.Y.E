package com.jarvis.app.brain

/**
 * Did he actually go? (2026-09-22) — the fusion that stops the gym nag when
 * the phone and watch already say he is training, so Jarvis never badgers a
 * man mid-set.
 *
 * The place and the pulse together (2026-10-13, Brian: "101 pulse doesn't mean am in the gym, location and
 * heartrate should both play a factor"). He walked from Hillside past the gym spot, the place read GYM for 33
 * minutes with his pulse at most 101, and Jarvis said "Gym done". Now:
 *
 *  - **place** is required: a pulse or steps anywhere else are not the gym;
 *  - **pulse** must agree when the watch has one: a peak at [trainingPulse] (his usual resting plus
 *    [TRAINING_OVER_RESTING], never under [ACTIVE_HR]) and a second reading near it;
 *  - **the watch off**: the place alone, for [PLACE_ONLY_MINUTES] or more.
 *
 * Deliberately conservative: it only *suppresses the nag* (marks the block
 * under way) and counts the day. It never ticks the exercises or advances the gym cycle.
 * Pure Kotlin so the thresholds are pinned on the JVM.
 */
object GymConfirm {
    /** A heart rate at or above this, freshly measured, reads as exertion. */
    const val ACTIVE_HR = 110

    /** Training is this far over his usual resting pulse. */
    const val TRAINING_OVER_RESTING = 25

    /** The first minutes at the gym, before a warm-up shows in the pulse: not yet a "no". */
    const val WARM_UP_MS = 15 * 60_000L

    /** At the gym with nothing from the watch: this long there is a session by the place alone. */
    const val PLACE_ONLY_MINUTES = 45L

    /** His pulse when training: [TRAINING_OVER_RESTING] over his usual resting, never under [ACTIVE_HR]. */
    fun trainingPulse(usualResting: Int?): Int = maxOf(ACTIVE_HR, (usualResting ?: 80) + TRAINING_OVER_RESTING)

    /**
     * Did the pulse say training between [fromMin] and [untilMin] (minutes of the day)? Null when the watch logged
     * nothing then. A peak at the training pulse and a second reading within 10 of it: one high reading is a stair,
     * and 101 is a walk.
     */
    fun trained(pulse: List<Pair<Int, Int>>, fromMin: Int, untilMin: Int, usualResting: Int?): Boolean? {
        val inStay = pulse.filter { (m, _) -> m in fromMin..untilMin }.map { it.second }
        if (inStay.isEmpty()) return null
        val bar = trainingPulse(usualResting)
        return inStay.max() >= bar && inStay.count { it >= bar - 10 } >= minOf(2, inStay.size)
    }

    /** How recent a heart-rate reading must be to count as "now". */
    const val HR_FRESH_MINUTES = 20L

    /** Steps since the block began that read as "he is up and moving", not sitting. */
    const val WINDOW_STEPS = 600

    /**
     * Whether to treat the gym block as under way from sensors: at a gym (a spot he named GYM), and the pulse up
     * or his feet moving — or no fresh pulse at all (the watch on the charger), where the place stands alone.
     * [latestHr]+[hrAt] the last heart rate and when; [stepsInWindow] steps since the block started; [now] epoch ms.
     */
    fun active(
        place: String?,
        latestHr: Int?,
        hrAt: Long?,
        stepsInWindow: Int?,
        now: Long,
        usualResting: Int? = null,
    ): Boolean {
        if (place == null || !place.contains("GYM", ignoreCase = true)) return false
        val fresh = latestHr != null && hrAt != null && now - hrAt <= HR_FRESH_MINUTES * 60_000L
        if (!fresh) return true
        if (latestHr!! >= trainingPulse(usualResting) - 10) return true
        return stepsInWindow != null && stepsInWindow >= WINDOW_STEPS
    }

    /**
     * The workout is over: the session ended with a tap, or every exercise of the day's workout was
     * ticked or skipped — whenever that happened, even before the block began (2026-09-29).
     */
    fun finished(workout: com.jarvis.app.sensors.Workout?, ticks: Set<Int>, skips: Set<Int>, session: com.jarvis.app.data.local.WorkoutRow?): Boolean {
        if (session?.endedAt != null) return true
        val count = workout?.exercises?.size ?: session?.exerciseCount ?: return false
        return count > 0 && (ticks + skips).count { it in 0 until count } >= count
    }

    /**
     * Today's stay at the gym that counts as a session, as (arrived, left — null while still there): at least
     * [VISIT_MINUTES] at GYM and the pulse of training in it, or [PLACE_ONLY_MINUTES] with nothing from the watch.
     */
    fun visitToday(
        placeChanges: List<com.jarvis.app.data.local.EventRow>,
        nowMs: Long,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        pulse: List<Pair<Int, Int>> = emptyList(),
        usualResting: Int? = null,
    ): Pair<Long, Long?>? = stays(placeChanges, nowMs).lastOrNull { (arrived, left) -> session(arrived, left ?: nowMs, zone, pulse, usualResting) }

    /** A stay at the gym this long is a session, ticked or not, when the pulse agrees. */
    const val VISIT_MINUTES = 20L

    /**
     * The days he went to the gym, by where he was and what his pulse did (2026-10-10: he trained 11:22–11:53,
     * nothing was ticked, so Jarvis still offered "Gym 17:00"). [pulseOf] gives a day's pulse log.
     */
    fun visitDays(
        placeChanges: List<com.jarvis.app.data.local.EventRow>,
        zone: java.time.ZoneId,
        nowMs: Long,
        pulseOf: (java.time.LocalDate) -> List<Pair<Int, Int>> = { emptyList() },
        usualResting: Int? = null,
    ): Set<java.time.LocalDate> =
        stays(placeChanges, nowMs).mapNotNull { (arrived, left) ->
            val day = java.time.Instant.ofEpochMilli(arrived).atZone(zone).toLocalDate()
            day.takeIf { session(arrived, left ?: nowMs, zone, pulseOf(day), usualResting) }
        }.toSet()

    /** When each gym session he really had began ([visitDays]'s stays, as arrival times). */
    fun visits(
        placeChanges: List<com.jarvis.app.data.local.EventRow>,
        zone: java.time.ZoneId,
        nowMs: Long,
        pulseOf: (java.time.LocalDate) -> List<Pair<Int, Int>> = { emptyList() },
        usualResting: Int? = null,
    ): List<java.time.ZonedDateTime> =
        stays(placeChanges, nowMs).mapNotNull { (arrived, left) ->
            val at = java.time.Instant.ofEpochMilli(arrived).atZone(zone)
            at.takeIf { session(arrived, left ?: nowMs, zone, pulseOf(at.toLocalDate()), usualResting) }
        }

    /**
     * How long he usually stays at the gym, the middle of his finished stays; null under three (2026-12-02, Brian: "i usually
     * go there for like an hour"). A block he is given is this long, never a guess of 75 minutes or the club's two hours.
     */
    fun usualStayMinutes(placeChanges: List<com.jarvis.app.data.local.EventRow>, nowMs: Long): Int? {
        val done = stays(placeChanges, nowMs).mapNotNull { (a, l) -> l?.let { ((it - a) / 60_000L).toInt() } }.filter { it in 20..240 }.sorted()
        return if (done.size < 3) null else done[done.size / 2]
    }

    /** Every stay at GYM of [VISIT_MINUTES] or more, as (arrived, left — null while still there). */
    private fun stays(placeChanges: List<com.jarvis.app.data.local.EventRow>, nowMs: Long): List<Pair<Long, Long?>> {
        val changes = placeChanges.filter { it.type == EventType.PLACE_CHANGED && it.refId != null }.sortedBy { it.at }
        return changes.mapIndexedNotNull { i, e ->
            if (!e.refId.equals("GYM", ignoreCase = true)) return@mapIndexedNotNull null
            val left = changes.getOrNull(i + 1)?.at
            if ((left ?: nowMs) - e.at < VISIT_MINUTES * 60_000L) null else e.at to left
        }
    }

    /** A stay from [arrived] to [until] is a session: the pulse of training in it, or long with no pulse at all. */
    private fun session(arrived: Long, until: Long, zone: java.time.ZoneId, pulse: List<Pair<Int, Int>>, usualResting: Int?): Boolean {
        val a = java.time.Instant.ofEpochMilli(arrived).atZone(zone)
        val u = java.time.Instant.ofEpochMilli(until).atZone(zone)
        val untilMin = if (u.toLocalDate() == a.toLocalDate()) u.hour * 60 + u.minute else 24 * 60 - 1
        return when (trained(pulse, a.hour * 60 + a.minute, untilMin, usualResting)) {
            true -> true
            false -> false
            null -> until - arrived >= PLACE_ONLY_MINUTES * 60_000L
        }
    }
}
