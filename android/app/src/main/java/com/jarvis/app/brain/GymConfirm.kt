package com.jarvis.app.brain

/**
 * Did he actually go? (2026-09-22) — the fusion that stops the gym nag when
 * the phone and watch already say he is training, so Jarvis never badgers a
 * man mid-set. Three independent witnesses, any one is enough:
 *
 *  - **place** — he is at a gym (a spot he named GYM), from the phone's
 *    constant location. Strongest, and true even with the watch on the charger.
 *  - **heart rate** — a fresh reading that is up, from the watch when worn.
 *  - **steps in the window** — he has been moving since the block began, from
 *    whichever app wrote them to Health Connect (phone step-counter or watch).
 *
 * Deliberately conservative: it only *suppresses the nag* (marks the block
 * under way). It never ticks the exercises or advances the gym cycle — that
 * still takes his tap, so a false positive costs a silence, never a fake log.
 * Pure Kotlin so the thresholds are pinned on the JVM.
 */
object GymConfirm {
    /** A heart rate at or above this, freshly measured, reads as exertion. */
    const val ACTIVE_HR = 110

    /** How recent a heart-rate reading must be to count as "now". */
    const val HR_FRESH_MINUTES = 20L

    /** Steps since the block began that read as "he is up and moving", not sitting. */
    const val WINDOW_STEPS = 600

    /**
     * Whether to treat the gym block as under way from sensors alone.
     * [place] is his current place category; [latestHr]+[hrAt] the last heart
     * rate and when; [stepsInWindow] steps since the block started; [now] epoch ms.
     */
    fun active(
        place: String?,
        latestHr: Int?,
        hrAt: Long?,
        stepsInWindow: Int?,
        now: Long,
    ): Boolean {
        if (place != null && place.contains("GYM", ignoreCase = true)) return true
        if (latestHr != null && latestHr >= ACTIVE_HR && hrAt != null && now - hrAt <= HR_FRESH_MINUTES * 60_000L) return true
        if (stepsInWindow != null && stepsInWindow >= WINDOW_STEPS) return true
        return false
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

    /** Today's stay at the gym that counts as a session, as (arrived, left — null while still there). */
    fun visitToday(placeChanges: List<com.jarvis.app.data.local.EventRow>, nowMs: Long): Pair<Long, Long?>? {
        val changes = placeChanges.filter { it.type == EventType.PLACE_CHANGED && it.refId != null }.sortedBy { it.at }
        return changes.mapIndexedNotNull { i, e ->
            if (!e.refId.equals("GYM", ignoreCase = true)) return@mapIndexedNotNull null
            val left = changes.getOrNull(i + 1)?.at
            if ((left ?: nowMs) - e.at < VISIT_MINUTES * 60_000L) null else e.at to left
        }.lastOrNull()
    }

    /** A stay at the gym this long is a session, ticked or not. */
    const val VISIT_MINUTES = 20L

    /**
     * The days he went to the gym, by where he was (2026-10-10: he trained 11:22–11:53, nothing was ticked, so
     * Jarvis still offered "Gym 17:00", counted him five days without, and kept the slot he had taken). A stay of
     * [VISIT_MINUTES] at GYM is a session; the stay still going counts from its arrival to [nowMs].
     */
    fun visitDays(placeChanges: List<com.jarvis.app.data.local.EventRow>, zone: java.time.ZoneId, nowMs: Long): Set<java.time.LocalDate> {
        val changes = placeChanges.filter { it.type == EventType.PLACE_CHANGED && it.refId != null }.sortedBy { it.at }
        return changes.mapIndexedNotNull { i, e ->
            if (!e.refId.equals("GYM", ignoreCase = true)) return@mapIndexedNotNull null
            val until = changes.getOrNull(i + 1)?.at ?: nowMs
            if (until - e.at < VISIT_MINUTES * 60_000L) return@mapIndexedNotNull null
            java.time.Instant.ofEpochMilli(e.at).atZone(zone).toLocalDate()
        }.toSet()
    }
}
