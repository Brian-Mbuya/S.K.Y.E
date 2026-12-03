package com.jarvis.app.brain

import com.jarvis.app.sensors.SleepNight
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * The body, from two sensors that each miss things (2026-10-09, Brian: "the steps on the watch and my
 * phone are not that accurate but they are two sensors, I may be with one and not the other so use both
 * of them … even sleep … notify if there's an anomaly, unusual amount of sleep, little sleep, not
 * walking, house too much"). Pure: the readings in, the fused day and anything unusual out.
 */
object BodySense {
    private const val HOUR = 60 * 60_000L

    /** Steps today, from the wrist and the pocket, and how each counted. */
    data class Steps(val total: Int, val watch: Int?, val phone: Int?, val hourly: IntArray) {
        /** "watch 1,920 · phone 2,310". */
        val split: String
            get() = listOfNotNull(watch?.let { "watch %,d".format(it) }, phone?.let { "phone %,d".format(it) }).joinToString(" · ")
    }

    /**
     * Each hour takes the higher of the two counts: an hour he wore the watch and left the phone on the
     * desk is the watch's, an hour the watch was charging is the phone's, and with both on him the one
     * that missed fewer steps (both undercount; neither overcounts by much).
     */
    /** Two readings of the same counter's hours, the higher each hour; null when neither has any. */
    fun maxHourly(a: IntArray?, b: IntArray?): IntArray? =
        if (a == null && b == null) null else IntArray(24) { h -> maxOf(a?.getOrNull(h) ?: 0, b?.getOrNull(h) ?: 0) }

    fun steps(watch: IntArray?, phone: IntArray?, watchTotal: Int? = null): Steps? {
        if (watch == null && phone == null && watchTotal == null) return null
        val hourly = IntArray(24) { h -> maxOf(watch?.getOrNull(h) ?: 0, phone?.getOrNull(h) ?: 0) }
        // The watch's count for the day without its hours (Health Connect, or a sync that did not pass by
        // hour): the day is at least what either counted, and both are named (2026-10-09, "calculate the
        // steps from both the watch and phone").
        val watchSum = listOfNotNull(watch?.sum(), watchTotal).maxOrNull()
        return Steps(maxOf(hourly.sum(), watchSum ?: 0), watchSum, phone?.sum(), hourly)
    }

    /**
     * The phone's step counter (cumulative since boot), sampled now and then, as steps by hour of [day].
     * A count that drops is a reboot (the new count is all new steps); a gap's steps are spread evenly
     * over its hours; more than 2.5 steps a second over a whole gap is a glitch, not walking.
     */
    fun phoneHourly(samples: List<Pair<Long, Long>>, day: LocalDate, zone: ZoneId): IntArray? {
        val sorted = samples.sortedBy { it.first }
        if (sorted.size < 2) return null
        val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val out = DoubleArray(24)
        var any = false
        for ((a, b) in sorted.zipWithNext()) {
            val span = b.first - a.first
            if (span <= 0 || b.first <= dayStart || a.first >= dayEnd) continue
            val delta = if (b.second >= a.second) b.second - a.second else b.second
            if (delta <= 0 || delta > span / 400 + 50) continue
            var t = maxOf(a.first, dayStart)
            val end = minOf(b.first, dayEnd)
            while (t < end) {
                val at = Instant.ofEpochMilli(t).atZone(zone)
                val next = at.truncatedTo(ChronoUnit.HOURS).plusHours(1).toInstant().toEpochMilli()
                val segment = minOf(end, next)
                out[at.hour] += delta.toDouble() * (segment - t) / span
                any = true
                t = segment
            }
        }
        return if (any) IntArray(24) { out[it].roundToInt() } else null
    }

    // --- sleep --------------------------------------------------------------------------------

    /**
     * A night as the watch staged it (0x32/0x33): each phase is (kind, minute of the day it began),
     * kind 0 awake, 1 light, 2 deep; the last phase is the wake. Phases run on past midnight.
     */
    fun watchNight(phases: List<Pair<Int, Int>>, wakeDay: LocalDate): SleepNight? {
        if (phases.size < 2) return null
        var offset = 0
        var previous = -1
        val timeline =
            phases.map { (kind, minute) ->
                if (previous >= 0 && minute + offset < previous) offset += 24 * 60
                previous = minute + offset
                kind to previous
            }
        val asleep = timeline.zipWithNext().filter { (a, _) -> a.first == 1 || a.first == 2 }.sumOf { (a, b) -> b.second - a.second }
        val fell = timeline.firstOrNull { it.first == 1 || it.first == 2 } ?: return null
        if (asleep !in 60..16 * 60) return null
        val bed = LocalTime.of((fell.second / 60) % 24, fell.second % 60)
        val end = timeline.last().second
        val wake = LocalTime.of((end / 60) % 24, end % 60)
        return SleepNight(wakeDay, bed, wake, asleep)
    }

    /**
     * A night as the phone saw it: the longest dark stretch between 19:00 and 14:00 the next day, with a
     * glance at the clock (the screen on for five minutes or less) not breaking it, and the glances not
     * counted as sleep. Only a stretch that has ended (he picked the phone up) is a night: while it is
     * still dark the wake is not known. Three hours at least, begun by 06:00.
     */
    /**
     * His hand on the phone as on/off marks (2026-10-09). His screen never times out, so a lit screen alone
     * never ends and never shows a night. Each touch (the screen coming on, an app brought up or put away,
     * an unlock) is an "on"; touches [gapMs] or less apart are one sitting, and a minute after a sitting's
     * last touch is an "off", as is the screen really going off. An hour with nothing touched is an hour
     * nobody was using it, lit or not.
     */
    fun handMarks(screen: List<Pair<Long, Boolean>>, touches: List<Long>, gapMs: Long = 20 * 60_000L): List<Pair<Long, Boolean>> {
        val hands = (touches + screen.filter { it.second }.map { it.first }).sorted()
        val marks = screen.filter { !it.second }.toMutableList()
        hands.forEachIndexed { i, t ->
            marks += t to true
            if (i == hands.lastIndex || hands[i + 1] - t > gapMs) marks += (t + 60_000L) to false
        }
        return marks.sortedBy { it.first }
    }

    fun screenNight(marks: List<Pair<Long, Boolean>>, wakeDay: LocalDate, zone: ZoneId, nowMs: Long): SleepNight? {
        val from = wakeDay.minusDays(1).atTime(19, 0).atZone(zone).toInstant().toEpochMilli()
        val to = minOf(wakeDay.atTime(14, 0).atZone(zone).toInstant().toEpochMilli(), nowMs)
        if (to - from < 3 * HOUR) return null
        val sorted = marks.sortedBy { it.first }
        // The screen's state as the window opens: the last mark before it, else the opposite of the first inside.
        val opening = sorted.lastOrNull { it.first < from }?.second ?: sorted.firstOrNull { it.first >= from }?.second?.not() ?: return null
        val dark = mutableListOf<Pair<Long, Long>>()
        var darkFrom: Long? = if (!opening) from else null
        for ((t, on) in sorted.filter { it.first in from..to }) {
            val d = darkFrom
            if (on && d != null) {
                dark += d to t
                darkFrom = null
            } else if (!on && d == null) {
                darkFrom = t
            }
        }
        if (dark.isEmpty()) return null
        // Join stretches a glance apart.
        val merged = mutableListOf<Triple<Long, Long, Long>>() // start, end, glanced
        for ((s, e) in dark) {
            val last = merged.lastOrNull()
            if (last != null && s - last.second <= 5 * 60_000L) merged[merged.lastIndex] = Triple(last.first, e, last.third + (s - last.second))
            else merged += Triple(s, e, 0L)
        }
        val latestStart = wakeDay.atTime(6, 0).atZone(zone).toInstant().toEpochMilli()
        val best = merged.filter { it.first <= latestStart && it.second - it.first >= 3 * HOUR }.maxByOrNull { it.second - it.first } ?: return null
        val minutes = ((best.second - best.first - best.third) / 60_000L).toInt()
        val bed = Instant.ofEpochMilli(best.first).atZone(zone).toLocalTime().withSecond(0).withNano(0)
        val wake = Instant.ofEpochMilli(best.second).atZone(zone).toLocalTime().withSecond(0).withNano(0)
        return SleepNight(wakeDay, bed, wake, minutes)
    }

    /** One night per morning: the watch's when it staged one, else Health Connect's, else the phone's. */
    /**
     * His nights, one a date. The phone first (2026-10-12, Brian: "the phone is a better measure of sleep
     * than the watch"): on his phone the watch had given the same 22:10–00:01, 111 minutes, three nights
     * running while he was up past 03:00. The watch fills only a date the phone has no night for, and
     * never with a night it already gave for another date (a stale record replayed), nor one under two
     * hours (a nap or a glitch, not a night).
     */
    fun nights(watch: List<SleepNight>, health: List<SleepNight>, phone: List<SleepNight>, now: java.time.LocalDateTime? = null): List<SleepNight> {
        val byDate = LinkedHashMap<LocalDate, SleepNight>()
        val replayed = watch.groupBy { it.bed to it.wake }.filterValues { it.size > 1 }.keys
        for (n in watch) if (n.minutes >= 120 && (n.bed to n.wake) !in replayed && !stillSyncing(n, now)) byDate[n.date] = n
        for (n in health) byDate[n.date] = n
        for (n in phone) byDate[n.date] = n
        // Tonight is not "last night" before morning (2026-12-01: at 01:58 Body said "last night 2h27", 22:41-01:34,
        // while he was still up): a night dated today counts from [MORNING] on.
        return byDate.values.filter { n -> now == null || n.date != now.toLocalDate() || !now.toLocalTime().isBefore(MORNING) }.sortedBy { it.date }
    }

    /** When a night dated today can be called last night. */
    val MORNING: LocalTime = LocalTime.of(5, 0)

    /**
     * A watch night that ended under an hour ago may still be syncing (the 29 Nov night read 22:41-01:34 at 01:58, then
     * 22:41-03:38 later): it waits until the watch has had an hour to send the rest.
     */
    private fun stillSyncing(n: SleepNight, now: java.time.LocalDateTime?): Boolean {
        if (now == null || n.date != now.toLocalDate()) return false
        val woke = n.date.atTime(n.wake).let { if (n.wake.isAfter(LocalTime.of(18, 0))) it.minusDays(1) else it }
        return java.time.Duration.between(woke, now).toMinutes() < 60
    }

    /** The middle of the usual: half above, half below. */
    fun median(values: Collection<Int>): Int? = values.sorted().takeIf { it.isNotEmpty() }?.let { it[it.size / 2] }

    /** His sitting pulse today: the middle reading of the hours he barely moved (fewer than 250 steps). */
    fun resting(pulse: List<Pair<Int, Int>>, hourly: IntArray?): Int? {
        val still = pulse.filter { (minute, _) -> hourly == null || hourly.getOrElse(minute / 60) { 0 } < 250 }.map { it.second }
        if (still.size < 6) return null
        return median(still)
    }

    // --- what is unusual -------------------------------------------------------------------------

    data class Reading(
        val now: ZonedDateTime,
        /** Up and about: not asleep, not in his sleep window. */
        val awake: Boolean,
        /** The newest pulse and when it was taken. */
        val pulse: Pair<Long, Int>? = null,
        /** His sitting pulse today, and the usual over the last days. */
        val resting: Int? = null,
        val usualResting: Int? = null,
        /** Steps this hour and today, fused. */
        val stepsThisHour: Int? = null,
        val steps: Int? = null,
        val lastNight: SleepNight? = null,
        /** His usual night, minutes. */
        val usualSleep: Int? = null,
        /** When he got home, while he is home. */
        val homeSince: Long? = null,
        val rainNext3h: Int? = null,
        /** Where a racing pulse is the point (the gym, a pitch: World.exertion) or a session is on. */
        val exerting: Boolean = false,
    )

    /** Something worth one notification: [key] makes it once (per day, per hour block, per departure). */
    data class Notice(val key: String, val title: String, val body: String, val why: String, val pressing: Boolean = false)

    fun hm(minutes: Int): String = "${minutes / 60}h%02d".format(minutes % 60)

    private fun clock(t: ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)

    fun anomalies(r: Reading): List<Notice> {
        val out = mutableListOf<Notice>()
        val nowMs = r.now.toInstant().toEpochMilli()
        val today = r.now.toLocalDate()
        // A pulse well above his sitting pulse while he is sitting.
        r.pulse?.takeIf { (at, _) -> nowMs - at in 0..20 * 60_000L }?.let { (_, bpm) ->
            val base = r.resting ?: r.usualResting ?: 75
            val sitting = (r.stepsThisHour ?: 0) < 300
            // On a bench between sets the steps are few and the pulse is high: that is the gym working,
            // not a worry (2026-10-11, World) — no "pulse high while sitting" at the gym or a pitch.
            if (r.awake && sitting && !r.exerting && bpm >= maxOf(100, base + 25)) {
                out += Notice("pulse-high:$today:${r.now.hour / 3}", "Pulse $bpm while sitting", "About $base is your sitting pulse. If you feel off: sit, breathe slowly, drink water.", "pulse $bpm, sitting pulse $base, ${r.stepsThisHour ?: 0} steps this hour")
            }
            if (r.awake && bpm <= 40) {
                out += Notice("pulse-low:$today", "Pulse $bpm — low", "Check the watch sits snug. If you feel faint, sit down.", "pulse $bpm while awake")
            }
        }
        // Last night: short or long against his own usual.
        r.lastNight?.takeIf { it.date == today && r.awake && r.now.hour < 14 }?.let { n ->
            val usual = r.usualSleep
            when {
                n.minutes < maxOf(5 * 60, (usual ?: 7 * 60) - 120) ->
                    out += Notice("sleep-short:$today", "Slept ${hm(n.minutes)} — short night", (usual?.let { "Your usual is ${hm(it)}. " } ?: "") + "Go easy today; an early night brings it back.", "slept ${n.minutes} min${usual?.let { ", usual $it" } ?: ""}")
                n.minutes > maxOf(10 * 60, (usual ?: 7 * 60) + 180) ->
                    out += Notice("sleep-long:$today", "Slept ${hm(n.minutes)} — longer than usual", (usual?.let { "Your usual is ${hm(it)}. " } ?: "") + "If you're unwell, take the day slow.", "slept ${n.minutes} min${usual?.let { ", usual $it" } ?: ""}")
            }
        }
        // Barely moved by mid-afternoon.
        r.steps?.takeIf { r.awake && r.now.hour >= 15 && it < 1_500 }?.let { steps ->
            out += Notice("steps-low:$today", "Only %,d steps today".format(steps), "A 20-minute walk is about 2,000.", "$steps steps by ${clock(r.now)}")
        }
        // Home all day.
        r.homeSince?.let { since ->
            val hours = (nowMs - since) / HOUR
            if (r.awake && hours >= 8 && r.now.hour in 12..19) {
                val home = Instant.ofEpochMilli(since).atZone(r.now.zone)
                // A walk only on a forecast that says dry; no forecast is not a dry one (2026-10-27).
                val out1 = when {
                    (r.rainNext3h ?: 0) >= 60 -> "Rain's coming, so maybe later — or the library."
                    r.rainNext3h == null -> "The library, or out for a bit?"
                    else -> "A walk, the library, or out for a bit?"
                }
                out += Notice("home-long:$today", "Home since ${clock(home)}", "$hours h in. $out1", "at home ${hours} h")
            }
        }
        return out
    }

    /**
     * Rain as he is about to leave (2026-10-08, Brian: "it's raining right now yet no alarm or notice and
     * I'm leaving in 9 mins"): from 45 minutes before a leave-by to 5 after, when it is raining now or
     * 60%+ likely within three hours. Not for an online thing.
     */
    /**
     * Rain coming, whether or not he is about to leave (2026-10-19, Brian: "alarm for rain"): a forecast of 60% or more
     * in the next three hours, while he is up, from 06:00 to 21:00, once a morning, an afternoon and an evening.
     */
    fun rainAhead(now: ZonedDateTime, awake: Boolean, weatherNow: String?, rainNext3h: Int?, rainWhen: String? = null): Notice? {
        if (!awake || now.hour !in 6..20 || (rainNext3h ?: 0) < 60) return null
        val band = when (now.hour) { in 6..11 -> "morning"; in 12..16 -> "afternoon"; else -> "evening" }
        val raining = weatherNow?.lowercase()?.contains(Regex("rain|drizzle|shower|thunder|storm")) == true
        return Notice(
            "rain-ahead:${now.toLocalDate()}:$band",
            if (raining) "Raining, and more to come" else "Rain coming in the next 3 hours",
            // When, from the hourly forecast (2026-10-29): "rain likely 15:00–17:00, peak 92% at 16:00".
            (rainWhen?.replaceFirstChar { it.uppercase() } ?: "$rainNext3h% chance in the next 3 h") + (weatherNow?.let { " · $it now" } ?: "") + " — take an umbrella if you go out",
            "forecast $rainNext3h% rain in the next 3 h",
            pressing = true,
        )
    }

    fun rain(now: ZonedDateTime, leaveAt: ZonedDateTime?, what: String?, online: Boolean, weatherNow: String?, rainNext3h: Int?): Notice? {
        if (leaveAt == null || online) return null
        val minutes = Duration.between(now, leaveAt).toMinutes()
        if (minutes !in -5..45) return null
        val raining = weatherNow?.lowercase()?.contains(Regex("rain|drizzle|shower|thunder|storm")) == true
        if (!raining && (rainNext3h ?: 0) < 60) return null
        val title = if (raining) "Raining — take an umbrella" else "Rain likely — take an umbrella"
        val body = listOfNotNull(weatherNow?.takeIf { raining }?.let { "$it now" }, rainNext3h?.let { "$it% in the next 3 h" }, "leave ${clock(leaveAt)}" + (what?.let { " for $it" } ?: "")).joinToString(" · ")
        return Notice("rain:${what ?: "out"}:${leaveAt.toLocalDate()}:${leaveAt.hour}", title, body, "leaving at ${clock(leaveAt)}, ${weatherNow ?: "?"}, rain ${rainNext3h ?: "?"}%", pressing = true)
    }

    /**
     * Too much phone today, against his own usual (2026-10-09, Brian: "actual stuff to nag about, use of phone
     * too much"). Said when today is past both four hours and his usual plus an hour and a half, then again at
     * each further two hours, never in the night; named by what took the time, with his exam season when it is on.
     */
    fun phoneTime(now: ZonedDateTime, todayMin: Int?, earlierDays: List<Int>, top: Pair<String, Int>?, awake: Boolean): Notice? {
        if (!awake || todayMin == null || earlierDays.size < 3 || now.hour !in 9..22) return null
        val usual = earlierDays.sorted()[earlierDays.size / 2]
        val over = todayMin - usual
        if (todayMin < 240 || over < 90) return null
        val step = (over - 90) / 120
        val most = top?.takeIf { it.second >= 30 }?.let { (app, min) -> " Most of it $app (${hm(min)})." } ?: ""
        val season = ExamSeason.line(now.toLocalDate())?.let { " $it." } ?: ""
        return Notice(
            "phone-long:${now.toLocalDate()}:$step",
            "Phone: ${hm(todayMin)} today",
            "${hm(over)} over your usual ${hm(usual)}.$most$season Put it down for an hour?",
            "screen $todayMin min today, usual $usual over ${earlierDays.size} days",
            pressing = true,
        )
    }

    /**
     * The gym, noticed (2026-10-10, Brian: "i was at the gym, yet it didn't register it … heart rate increased a lot
     * yet nothing happened"): once a stay there counts as a session, said once — how long, and his pulse at its
     * highest when the watch logged it. The day's gym offer and any gym he took are done with it.
     */
    fun gymLogged(now: ZonedDateTime, arrived: Long, left: Long?, pulse: List<Pair<Int, Int>>): Notice {
        val zone = now.zone
        val start = Instant.ofEpochMilli(arrived).atZone(zone)
        val end = left?.let { Instant.ofEpochMilli(it).atZone(zone) }
        val minutes = Duration.between(start, end ?: now).toMinutes()
        val from = start.hour * 60 + start.minute
        val until = end?.let { it.hour * 60 + it.minute } ?: (now.hour * 60 + now.minute)
        val peak = pulse.filter { (m, _) -> m in from..until }.maxOfOrNull { it.second }
        val title = if (end == null) "At the gym — ${minutes} min in" else "Gym done — $minutes min"
        val body = listOfNotNull("${clock(start)}–${end?.let { clock(it) } ?: "now"}", peak?.let { "pulse up to $it" }, "counted for today").joinToString(" · ") + "."
        return Notice("gym-logged:${now.toLocalDate()}", title, body, "at the gym ${minutes} min${peak?.let { ", peak pulse $it" } ?: ""}")
    }

    /** The watch has not been with the phone for two hours while he is up (2026-10-09: "notify me"). */
    fun watchOff(now: ZonedDateTime, connected: Boolean, lastSeenAt: Long?, linkLostAt: Long?, awake: Boolean): Notice? {
        if (connected || !awake) return null
        val since = listOfNotNull(lastSeenAt, linkLostAt).maxOrNull() ?: return null
        val gone = now.toInstant().toEpochMilli() - since
        if (gone < 2 * HOUR) return null
        val at = Instant.ofEpochMilli(since).atZone(now.zone)
        return Notice("watch-off:${since / HOUR}", "Watch off the phone for ${gone / HOUR} h", "Since ${clock(at)}. Tap Accept to relink, or open oraimo once.", "no word from the watch since ${clock(at)}")
    }
}
