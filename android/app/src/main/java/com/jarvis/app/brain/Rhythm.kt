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

    /**
     * When he really gets up — the watch where it saw the night, the screen otherwise — over the last
     * fortnight, counting only mornings with nothing early ([free]) when there are enough of them.
     * The wake for a free day once he has not stated one (2026-10-01: "not fixed" — the plan follows
     * his mornings, not a 06:30 he never keeps). Null on thin evidence.
     */
    fun usualWake(
        screen: List<Pair<Long, Boolean>>,
        now: ZonedDateTime,
        watchSleep: List<SleepNight> = emptyList(),
        free: (LocalDate) -> Boolean = { true },
    ): LocalTime? {
        val since = now.toInstant().toEpochMilli() - LOOKBACK_DAYS * 86_400_000L
        val cutoff = now.toLocalDate().minusDays(LOOKBACK_DAYS)
        val watch = trusted(watchSleep).filter { !it.date.isBefore(cutoff) && it.date.isBefore(now.toLocalDate()) }.associate { it.date to it.wake }
        val phone = wakePerDay(screen.filter { it.first >= since }, now.zone).filterKeys { it.isBefore(now.toLocalDate()) }
        val freeMornings = merge(watch.filterKeys(free), phone.filterKeys(free))
        val times = if (freeMornings.times.size >= MIN_SAMPLES) freeMornings.times else merge(watch, phone).times
        return medianWake(times)?.let { round5(it) }
    }

    /** A watch night shorter than this is a nap or a broken reading, never the night. */
    const val WATCH_NIGHT_MIN_MINUTES = 180

    /**
     * The watch nights worth believing (2026-11-13). The watch was "the better witness" and won every night it had, but
     * what it had on his phone were stale copies: the same 22:10 to 00:58 filed under three dates, 83 minutes long. Those
     * put his "usual wake" at 04:55 while his phone showed him getting up between 07:45 and 11:17, and bedtime 21:30,
     * breakfast 05:45 and a 06:00 gym all followed from it. Every one of those copies was under three hours (83 and
     * 169 minutes). A night that short is not evidence of when he gets up; the phone's own reading stands for that date.
     */
    fun trusted(watchSleep: List<SleepNight>): List<SleepNight> = watchSleep.filter { it.minutes >= WATCH_NIGHT_MIN_MINUTES }

    /**
     * One night per date from what was actually witnessed: a believable watch night, else the night read from his
     * touches on the phone. The first version of [trusted] alone changed nothing on his phone (build 633 still said
     * 05:15): with the watch set aside, the fallback was "the screen first lit after 04:00", and on the nights he is
     * awake at 04:00 that is not a morning. The phone's own nights already had it right.
     */
    fun witnessed(watchSleep: List<SleepNight>, phoneNights: List<SleepNight>): List<SleepNight> {
        val watch = trusted(watchSleep).associateBy { it.date }
        val phone = trusted(phoneNights).associateBy { it.date }
        return (phone + watch).values.sortedBy { it.date }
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
     * Fused, per night: the watch is the better witness, but he won't always
     * wear it — so for each night Jarvis takes the watch when it has that
     * night and the phone's screen proxy otherwise, never all-or-nothing. The
     * proposal names where the evidence came from ("your watch", "your phone",
     * or both), so a mixed fortnight still reads honestly. Same drift threshold
     * either way — the source changes the evidence, never the bar.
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
        val nights = trusted(watchSleep).filter { !it.date.isBefore(cutoff) }
        val recent = screen.filter { it.first >= since }
        val out = mutableListOf<Proposal>()

        // Wake is filed under the morning; the watch wins that date, the screen fills the rest.
        val wake = merge(nights.associate { it.date to it.wake }, wakePerDay(recent, zone))
        // Bedtime belongs to the evening before the wake, so the watch night keys back a day.
        val bed = merge(nights.associate { it.date.minusDays(1) to it.bed }, sleepPerDay(recent, zone))

        val wakeTarget = routine.wakeTarget
        val observedWake = medianWake(wake.times)
        if (wakeTarget != null && observedWake != null) {
            if (Math.abs(minutesBetween(wakeTarget, observedWake)) >= WAKE_DRIFT_MINUTES) {
                val to = round5(observedWake)
                if (to != wakeTarget) {
                    out += Proposal(
                        "wake", to.toString(),
                        "Move your wake to $to?",
                        "${witness(wake)} has you rising around $to the last ${wake.times.size} mornings, not $wakeTarget. Everything that starts your day would shift with it.",
                        wake.times.size,
                    )
                }
            }
        }

        val bedtime = routine.bedtimeLatest
        val observedSleep = medianSleep(bed.times)
        if (bedtime != null && observedSleep != null) {
            if (Math.abs(minutesBetween(bedtime, observedSleep)) >= BEDTIME_DRIFT_MINUTES) {
                val to = round5(observedSleep)
                // Never "match the plan" to a late night (2026-11-03, Brian: "shouldn't I be recommended to sleep early"):
                // a bedtime past half an hour after the healthy one is coached ([Coach]), never adopted as the target.
                if (to != bedtime && SleepCard.lateBy(to) <= 30) {
                    out += Proposal(
                        "bedtime", to.toString(),
                        "Your nights end nearer $to",
                        "${witness(bed)} has you asleep nearer $to the last ${bed.times.size} nights, not $bedtime. Match the plan to that, or keep the target as a nudge?",
                        bed.times.size,
                    )
                }
            }
        }
        return out
    }

    /** The merged nightly times, and how many came from the watch. */
    private data class Fused(val times: List<LocalTime>, val watchNights: Int)

    /** Prefer the watch for a date; fall back to the phone's screen proxy for the rest. */
    private fun merge(watch: Map<LocalDate, LocalTime>, phone: Map<LocalDate, LocalTime>): Fused {
        val times = mutableListOf<LocalTime>()
        var fromWatch = 0
        for (date in (watch.keys + phone.keys)) {
            val w = watch[date]
            if (w != null) {
                times += w
                fromWatch++
            } else {
                phone[date]?.let { times += it }
            }
        }
        return Fused(times, fromWatch)
    }

    /** Who saw it: the watch, the phone, or both — so the reason is never dishonest about its source. */
    private fun witness(f: Fused): String {
        val total = f.times.size
        return when {
            f.watchNights == 0 -> "Your phone"
            f.watchNights >= total -> "Your watch"
            else -> "Your watch (and your phone on the nights it was off)"
        }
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
        if (field == "weekly") return WeeklyHabits.apply(routine, value)
        val t = runCatching { LocalTime.parse(value) }.getOrNull() ?: return routine
        return when (field) {
            "wake" -> routine.copy(wakeTarget = t)
            "bedtime" -> routine.copy(bedtimeLatest = t)
            "gymStart" -> routine.copy(gymStart = t)
            else -> routine
        }
    }
}
