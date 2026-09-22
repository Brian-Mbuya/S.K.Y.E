package com.jarvis.app.brain

import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The JARVIS trait, made deterministic (2026-09-22): notice how Brian
 * actually lives and offer to adjust the plan to match — always with the
 * reason and the sample count, never silently. "Sir, you've been rising
 * nearer seven than half-six; shall I move your morning?" is a threshold
 * over the screen readings the phone already keeps, not a model's hunch.
 *
 * Nothing here changes anything. It produces *proposals*; a proposal is a
 * card with Adjust / Keep, and only a tap moves the routine. Life is
 * unpredictable, so the plan is never fixed — but every change traces back
 * to a stated fact about the last two weeks.
 *
 * Pure Kotlin so every threshold is pinned on the JVM.
 */
object RhythmAnalytics {
    /** Enough days of a habit before Jarvis reads it as one, not a fluke. */
    const val MIN_SAMPLES = 5

    /** A wake drift smaller than this is noise; larger is worth proposing. */
    const val WAKE_DRIFT_MINUTES = 20L
    const val BEDTIME_DRIFT_MINUTES = 30L
    private const val LOOKBACK_DAYS = 14L

    /** One thing Jarvis proposes to change, and why. [field]+[value] are how the tap applies it. */
    data class Proposal(
        val setting: String,
        /** "06:50" — the value a tap would set. */
        val value: String,
        val title: String,
        val reason: String,
        val samples: Int,
    ) {
        val id: String get() = "adjust:$setting:$value"
    }

    /**
     * When the screen first lit after the night, per day: the wake proxy.
     * A reading counts once it is at or after 04:00 local — earlier ones are
     * the tail of the night before.
     */
    fun wakePerDay(screen: List<Pair<Long, Boolean>>, zone: ZoneId): Map<LocalDate, LocalTime> {
        val out = mutableMapOf<LocalDate, LocalTime>()
        for ((at, on) in screen.sortedBy { it.first }) {
            if (!on) continue
            val t = java.time.Instant.ofEpochMilli(at).atZone(zone)
            if (t.toLocalTime() < LocalTime.of(4, 0)) continue
            out.putIfAbsent(t.toLocalDate(), t.toLocalTime())
        }
        return out
    }

    /**
     * When the screen last lit before the night ended, per evening: the sleep
     * proxy. The window runs 16:00 to 04:00 the next day and is filed under
     * the evening's date, so a 00:30 scroll is that night's, not tomorrow's.
     */
    fun sleepPerDay(screen: List<Pair<Long, Boolean>>, zone: ZoneId): Map<LocalDate, LocalTime> {
        val out = mutableMapOf<LocalDate, LocalTime>()
        for ((at, on) in screen.sortedBy { it.first }) {
            if (!on) continue
            val t = java.time.Instant.ofEpochMilli(at).atZone(zone)
            val local = t.toLocalTime()
            val eveningDate = if (local < LocalTime.of(4, 0)) t.toLocalDate().minusDays(1) else t.toLocalDate()
            if (local in LocalTime.of(4, 1)..LocalTime.of(15, 59)) continue
            out[eveningDate] = local // later readings overwrite, leaving the last
        }
        return out
    }

    /** The median wake, plain minutes of the day. */
    fun medianWake(times: Collection<LocalTime>): LocalTime? {
        if (times.size < MIN_SAMPLES) return null
        val minutes = times.map { it.hour * 60 + it.minute }.sorted()
        return minuteToTime(minutes[minutes.size / 2])
    }

    /** The median sleep, measured from 18:00 so after-midnight values average sanely. */
    fun medianSleep(times: Collection<LocalTime>): LocalTime? {
        if (times.size < MIN_SAMPLES) return null
        val since = times.map { val m = it.hour * 60 + it.minute; if (m < 4 * 60) m + 24 * 60 else m }.sorted()
        return minuteToTime(since[since.size / 2] % (24 * 60))
    }

    private fun minuteToTime(m: Int): LocalTime = LocalTime.of((m / 60) % 24, m % 60)

    private fun round5(t: LocalTime): LocalTime {
        val m = Math.round((t.hour * 60 + t.minute) / 5.0).toInt() * 5
        return minuteToTime(m % (24 * 60))
    }

    /**
     * What Jarvis would offer to adjust, given the last two weeks. Only when a
     * routine is stated, the target exists, and the drift is real over enough days.
     *
     * The watch is the better witness: if [watchSleep] has enough real nights
     * within the window, its wake and bedtime replace the screen proxy, and the
     * proposal says so ("your watch has you rising…"). Otherwise Jarvis falls
     * back to when the screen first lit and last went dark. Same thresholds either
     * way, so the source changes the evidence, never the bar.
     */
    fun proposals(
        routine: Routine,
        screen: List<Pair<Long, Boolean>>,
        now: ZonedDateTime,
        watchSleep: List<SleepNight> = emptyList(),
    ): List<Proposal> {
        if (!routine.enabled) return emptyList()
        val zone = now.zone
        val since = now.toInstant().toEpochMilli() - LOOKBACK_DAYS * 86_400_000L
        val cutoff = now.toLocalDate().minusDays(LOOKBACK_DAYS)
        val nights = watchSleep.filter { !it.date.isBefore(cutoff) }
        val fromWatch = nights.size >= MIN_SAMPLES
        val recent = screen.filter { it.first >= since }
        val out = mutableListOf<Proposal>()

        val wakeTarget = routine.wakeTarget
        val wakes = if (fromWatch) nights.map { it.wake } else wakePerDay(recent, zone).values.toList()
        val observedWake = medianWake(wakes)
        if (wakeTarget != null && observedWake != null) {
            val drift = Math.abs(minutesBetween(wakeTarget, observedWake))
            if (drift >= WAKE_DRIFT_MINUTES) {
                val to = round5(observedWake)
                if (to != wakeTarget) {
                    val evidence =
                        if (fromWatch) {
                            "Your watch has you rising around $to the last ${wakes.size} mornings, not $wakeTarget."
                        } else {
                            "You've woken around $to the last ${wakes.size} days, not $wakeTarget."
                        }
                    out += Proposal(
                        "wake", to.toString(),
                        "Move your wake to $to?",
                        "$evidence Everything that starts your day would shift with it.",
                        wakes.size,
                    )
                }
            }
        }

        val bedtime = routine.bedtimeLatest
        val sleeps = if (fromWatch) nights.map { it.bed } else sleepPerDay(recent, zone).values.toList()
        val observedSleep = medianSleep(sleeps)
        if (bedtime != null && observedSleep != null) {
            val drift = Math.abs(minutesBetween(bedtime, observedSleep))
            if (drift >= BEDTIME_DRIFT_MINUTES) {
                val to = round5(observedSleep)
                if (to != bedtime) {
                    val evidence =
                        if (fromWatch) {
                            "Your watch has you asleep nearer $to the last ${sleeps.size} nights, not $bedtime."
                        } else {
                            "The screen's been going dark around $to the last ${sleeps.size} nights, not $bedtime."
                        }
                    out += Proposal(
                        "bedtime", to.toString(),
                        "Your nights end nearer $to",
                        "$evidence Match the plan to that, or keep the target as a nudge?",
                        sleeps.size,
                    )
                }
            }
        }
        return out
    }

    /** Signed minutes from a to b, wrapped to ±12h so 23:50→00:10 is +20, not −1420. */
    private fun minutesBetween(a: LocalTime, b: LocalTime): Long {
        var d = (b.hour * 60 + b.minute) - (a.hour * 60 + a.minute).toLong()
        if (d > 12 * 60) d -= 24 * 60
        if (d < -12 * 60) d += 24 * 60
        return d
    }

    /** Apply an accepted proposal to the routine. The one place a rhythm change is written. */
    fun apply(routine: Routine, field: String, value: String): Routine {
        val t = runCatching { LocalTime.parse(value) }.getOrNull() ?: return routine
        return when (field) {
            "wake" -> routine.copy(wakeTarget = t)
            "bedtime" -> routine.copy(bedtimeLatest = t)
            "gymStart" -> routine.copy(gymStart = t)
            else -> routine
        }
    }
}
