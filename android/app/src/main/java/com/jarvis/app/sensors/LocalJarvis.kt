package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.DecisionRow
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * Jarvis, on the phone (v5, 2026-09-20).
 *
 * The Dell has no GPU and the rules need none, so the phone decides for
 * itself: the same candidates and the same gates as `app/learning` on the
 * server, over what is already here — the readings, the timetable, the
 * ledger, the decision log. The Dell gets the decisions when the link is
 * back and stays the record; it is no longer the thing a notification waits
 * on. Pure Kotlin so every rule can be pinned on the JVM.
 */
data class Situation(
    val now: ZonedDateTime,
    val battery: BatteryReading?,
    val drainPctPerHour: Double?,
    /** The last 7 days of drain readings, today excluded, for "usual". */
    val drainHistory: List<Double>,
    /** Places the phone has charged at before, most often first. */
    val knownSockets: List<String>,
    val place: String?,
    val screenOn: Boolean?,
    val screenOnMinutes: Int?,
    val slots: List<CachedSlot>,
    val money: MoneySummary?,
    val doNotDisturb: Boolean = false,
    // The routine (2026-09-20): tonight's bedtime, this morning's wake, and
    // when the phone was last touched — what the nags read.
    val routine: Routine = Routine(),
    val bedtime: LocalTime? = null,
    val wake: LocalTime? = null,
    val lastInteractiveAt: Long? = null,
    val nagsEnabled: Boolean = true,
)

/**
 * [repeatMinutes] makes a candidate a nag: said again every so many minutes
 * while the condition holds, through quiet hours and past the daily cap,
 * because that is the point — a phone still off the charger at 2 %, a screen
 * still lit an hour after bedtime. Dismissing a nag does not disable it; the
 * toggle in Settings does.
 */
data class Candidate(
    val action: String,
    val confidence: Double,
    val reasons: List<String>,
    val urgent: Boolean = false,
    val repeatMinutes: Long? = null,
)

data class Decision(
    val id: String,
    val action: String,
    val reasons: List<String>,
    val suppressedBy: String?,
    val urgent: Boolean,
) {
    val speaks: Boolean
        get() = action != LocalJarvis.DO_NOTHING
}

object LocalJarvis {
    const val DO_NOTHING = "DO_NOTHING"

    // The same numbers as the server's candidates.py, so the two agree.
    const val CHARGE_BELOW_PCT = 20
    const val URGENT_BELOW_PCT = 10
    const val DRAIN_RATIO = 2.0
    const val DRAIN_BASELINE_READINGS = 5
    const val SCREEN_BREAK_MINUTES = 120
    const val CLASS_LEAD_MINUTES = 45L
    const val BALANCE_FLOOR_KES = 200.0
    private val AWAY_PLACES = setOf("HOME", "HOSTEL", "TOWN", "GYM")

    // Gates — the same thresholds as gates.py.
    const val MIN_CONFIDENCE = 0.55
    const val MIN_CONFIDENCE_SENSITIVE = 0.80
    val QUIET_FROM: LocalTime = LocalTime.of(23, 0)
    val QUIET_UNTIL: LocalTime = LocalTime.of(7, 0)
    const val GLOBAL_COOLDOWN_MIN = 90L
    const val PER_ACTION_COOLDOWN_MIN = 360L
    const val URGENT_REPEAT_MIN = 45L
    const val MAX_PER_DAY = 4
    const val DISMISSALS_BEFORE_BACKOFF = 3
    const val BACKOFF_DAYS = 30L
    const val STOP_DAYS = 30L
    private val SENSITIVE = setOf("FINANCIAL_WARNING", "SURFACE_COMMITMENT")

    /** The nags: repeat while the condition holds; a dismissal is not a stop. */
    val NAG_ACTIONS = setOf("CHARGE_NOW", "SLEEP_NOW", "WAKE_UP", "CHARGE_OVERNIGHT")
    const val CHARGE_NAG_MIN = 30L
    const val CHARGE_URGENT_NAG_MIN = 15L
    const val SLEEP_NAG_MIN = 15L
    const val WAKE_NAG_MIN = 10L
    const val WAKE_GRACE_MIN = 20L
    const val OVERNIGHT_CHARGE_BELOW_PCT = 70

    /** What could be said right now. Usually nothing. */
    fun propose(s: Situation): List<Candidate> {
        val out = mutableListOf<Candidate>()
        s.battery?.let { out += battery(s, it) }
        out += screen(s)
        out += leaveForClass(s)
        s.money?.let { out += money(it) }
        if (s.nagsEnabled) out += routineNags(s)
        return out
    }

    // --- the routine's nags -----------------------------------------------------------

    private fun minutesSince(t: LocalTime, now: ZonedDateTime): Long {
        val today = now.toLocalDate().atTime(t).atZone(now.zone)
        val at = if (today.isAfter(now)) today.minusDays(1) else today
        return java.time.Duration.between(at, now).toMinutes()
    }

    private fun screenLit(s: Situation): Boolean {
        if (s.screenOn == true) return true
        val last = s.lastInteractiveAt ?: return false
        return s.now.toInstant().toEpochMilli() - last < 5 * 60_000L
    }

    private fun routineNags(s: Situation): List<Candidate> {
        val out = mutableListOf<Candidate>()
        val t = s.now.toLocalTime()
        val bedtime = s.bedtime
        // Sleep: past bedtime and the screen is still lit. Every 15 minutes
        // until it goes dark — the good kind of nagging, his words.
        if (bedtime != null) {
            val sinceBed = minutesSince(bedtime, s.now)
            val inNight = t >= bedtime || t < LocalTime.of(4, 0)
            if (inNight && sinceBed in 0..300 && screenLit(s)) {
                val label = if (sinceBed < 5) "Bedtime." else "Bedtime was ${bedtime} — $sinceBed min ago."
                val charger = if (s.battery?.charging == false) " Put it on the charger." else ""
                out += Candidate("SLEEP_NOW", 0.9, listOf("$label Phone down.$charger"), urgent = sinceBed >= 45, repeatMinutes = SLEEP_NAG_MIN)
            }
        }
        // Overnight charge: from wind-down, not charging and under 70 % — once an evening.
        if (t >= s.routine.windDown) {
            s.battery?.let { b ->
                if (!b.charging && b.pct < OVERNIGHT_CHARGE_BELOW_PCT) {
                    out += Candidate("CHARGE_OVERNIGHT", 0.7, listOf("${b.pct}% and not on the charger for the night"))
                }
            }
        }
        // Wake: twenty minutes past the wake time, the phone untouched since the night.
        val wake = s.wake
        val last = s.lastInteractiveAt
        if (wake != null && last != null) {
            val sinceWake = minutesSince(wake, s.now)
            val untouchedMin = (s.now.toInstant().toEpochMilli() - last) / 60_000L
            if (sinceWake in WAKE_GRACE_MIN..150 && untouchedMin >= 240 && s.screenOn != true) {
                out += Candidate("WAKE_UP", 0.95, listOf("Up. It is ${t.withSecond(0).withNano(0)}; you meant $wake."), urgent = true, repeatMinutes = WAKE_NAG_MIN)
            }
        }
        // Wind down: at the hour, screen on — once, gently.
        val sinceWind = minutesSince(s.routine.windDown, s.now)
        if (sinceWind in 0..20 && screenLit(s)) {
            out += Candidate("WIND_DOWN", 0.6, listOf("${s.routine.windDown} — phone down, tomorrow ready"))
        }
        return out
    }

    private fun battery(s: Situation, b: BatteryReading): List<Candidate> {
        val out = mutableListOf<Candidate>()
        val drain = s.drainPctPerHour
        if (b.pct <= CHARGE_BELOW_PCT && !b.charging) {
            val urgent = b.pct <= URGENT_BELOW_PCT
            var confidence = 0.6 + (CHARGE_BELOW_PCT - b.pct) / CHARGE_BELOW_PCT.toDouble() * 0.3
            val reasons = mutableListOf<String>()
            reasons +=
                if (urgent && drain != null && drain > 0) "${b.pct}% and not charging — about ${(b.pct / drain * 60).toInt()} min left"
                else "${b.pct}% and not charging"
            if (drain != null && drain > 0) {
                val emptyAt = s.now.plusMinutes((b.pct / drain * 60).toLong())
                classesToday(s).firstOrNull { !it.start.isAfter(emptyAt) && it.end.isAfter(emptyAt) }?.let { c ->
                    confidence += 0.1
                    reasons += "${c.code} runs until ${c.end.toLocalTime()}, past the projected empty at ${emptyAt.toLocalTime().withSecond(0).withNano(0)}"
                }
            }
            val place = s.place?.uppercase()
            if (place != null && place != "HOSTEL") {
                reasons +=
                    when {
                        place in s.knownSockets -> "you have charged at ${place.lowercase()} before"
                        s.knownSockets.isNotEmpty() -> "nearest socket you have used: ${s.knownSockets.first().lowercase()}"
                        else -> "at ${place.lowercase()}, not the hostel"
                    }
            }
            out +=
                Candidate(
                    "CHARGE_NOW",
                    minOf(0.98, maxOf(confidence, if (urgent) 0.85 else 0.0)),
                    reasons,
                    urgent,
                    repeatMinutes = if (s.nagsEnabled) (if (urgent) CHARGE_URGENT_NAG_MIN else CHARGE_NAG_MIN) else null,
                )
        }
        if (drain != null && drain > 0 && !b.charging && s.drainHistory.size >= DRAIN_BASELINE_READINGS) {
            val usual = median(s.drainHistory)
            if (usual > 0 && drain >= DRAIN_RATIO * usual) {
                val ratio = drain / usual
                out += Candidate("UNUSUAL_DRAIN", minOf(0.9, 0.6 + (ratio - DRAIN_RATIO) * 0.1), listOf("${drain.toInt()}%/hr today against your ${usual.toInt()}%/hr usual"))
            }
        }
        return out
    }

    private fun screen(s: Situation): List<Candidate> {
        val on = s.screenOnMinutes ?: return emptyList()
        if (s.screenOn == false || on < SCREEN_BREAK_MINUTES) return emptyList()
        val hours = on / 60.0
        return listOf(Candidate("TAKE_A_BREAK", minOf(0.9, 0.6 + (hours - 2.0) * 0.1), listOf("screen on for ${"%.1f".format(hours)} h without a break")))
    }

    data class ClassToday(val code: String, val start: ZonedDateTime, val end: ZonedDateTime)

    fun classesToday(s: Situation): List<ClassToday> =
        s.slots.mapNotNull { slot ->
            if (slot.weekday != s.now.dayOfWeek.value - 1) return@mapNotNull null
            val zone = runCatching { ZoneId.of(slot.tz) }.getOrNull() ?: s.now.zone
            val start = runCatching { LocalTime.parse(slot.startTime) }.getOrNull() ?: return@mapNotNull null
            val end = runCatching { LocalTime.parse(slot.endTime) }.getOrNull() ?: start.plusHours(1)
            val day = s.now.withZoneSameInstant(zone).toLocalDate()
            ClassToday(slot.courseCode, day.atTime(start).atZone(zone), day.atTime(end).atZone(zone))
        }

    private fun leaveForClass(s: Situation): List<Candidate> {
        val place = s.place?.uppercase() ?: return emptyList()
        if (place !in AWAY_PLACES) return emptyList()
        for (c in classesToday(s).sortedBy { it.start }) {
            val until = java.time.Duration.between(s.now, c.start).toMinutes()
            if (until in 1..CLASS_LEAD_MINUTES) {
                return listOf(
                    Candidate(
                        "LEAVE_FOR_CLASS",
                        minOf(0.95, 0.55 + (CLASS_LEAD_MINUTES - until) / CLASS_LEAD_MINUTES.toDouble() * 0.4),
                        listOf("${c.code} starts in $until min", "currently at ${place.lowercase()}, not on campus"),
                    )
                )
            }
        }
        return emptyList()
    }

    /**
     * Money, against his own budgets: what he has after Fuliza against a
     * floor; today's and the week's pace against KSh 150 and KSh 1,000.
     */
    private fun money(m: MoneySummary): List<Candidate> {
        val out = mutableListOf<Candidate>()
        val have = m.position.effectiveKes
        if (have != null && have < BALANCE_FLOOR_KES) {
            val reason =
                if (m.position.fulizaOutstandingKes > 0)
                    "M-Pesa ${Money.format(maxOf(m.position.balanceKes ?: 0.0, 0.0))} with Fuliza ${Money.format(m.position.fulizaOutstandingKes)} owed" +
                        (m.position.fulizaDue?.let { " by $it" } ?: "")
                else "M-Pesa balance is ${Money.format(have)}, under ${Money.format(BALANCE_FLOOR_KES)}"
            out += Candidate("FINANCIAL_WARNING", 0.85, listOf(reason))
        }
        val today = m.today
        val week = m.week
        when {
            today.over ->
                out += Candidate("FINANCIAL_WARNING", 0.9, listOf("${Money.format(today.spentKes)} out today — over the ${Money.format(today.budgetKes)} a day"))
            today.onCourseToOverstep ->
                out += Candidate(
                    "FINANCIAL_WARNING",
                    0.82,
                    listOf("${Money.format(today.spentKes)} out by ${"%02d:00".format((today.elapsed * 24).toInt())} — at this rate ${Money.format(today.projectedKes)} today, budget ${Money.format(today.budgetKes)}"),
                )
        }
        when {
            week.over ->
                out += Candidate("FINANCIAL_WARNING", 0.88, listOf("${Money.format(week.spentKes)} out this week — over the ${Money.format(week.budgetKes)} a week"))
            week.onCourseToOverstep && !today.over && !today.onCourseToOverstep ->
                out += Candidate("FINANCIAL_WARNING", 0.81, listOf("${Money.format(week.spentKes)} out this week — on course for ${Money.format(week.projectedKes)}, budget ${Money.format(week.budgetKes)}"))
        }
        return out
    }

    // --- the gates ------------------------------------------------------------------

    /** The gate that stops a candidate, or null when it may be said. */
    fun gate(c: Candidate, s: Situation, history: List<DecisionRow>): String? {
        val floor = if (c.action in SENSITIVE) MIN_CONFIDENCE_SENSITIVE else MIN_CONFIDENCE
        if (c.confidence < floor) return "low_confidence"
        if (s.doNotDisturb) return "do_not_disturb"
        val nowMs = s.now.toInstant().toEpochMilli()
        val same = history.filter { it.action == c.action }
        val stopped = same.filter { it.response == "stop_this" }
        if (stopped.any { nowMs - it.at < STOP_DAYS * 86_400_000L }) return "user_said_stop"
        c.repeatMinutes?.let { every ->
            // A nag: only its own repeat interval stands between it and the screen.
            if (same.any { nowMs - it.at < every * 60_000L }) return "repeat_cooldown"
            return null
        }
        if (same.count { it.response == "dismissed" && nowMs - it.at < BACKOFF_DAYS * 86_400_000L } >= DISMISSALS_BEFORE_BACKOFF) return "dismissed_repeatedly"
        if (c.urgent) {
            if (same.any { nowMs - it.at < URGENT_REPEAT_MIN * 60_000L }) return "repeat_cooldown"
            return null
        }
        val t = s.now.toLocalTime()
        if (t >= QUIET_FROM || t < QUIET_UNTIL) return "quiet_hours"
        if (s.battery?.charging == true && s.screenOn == false && (t >= QUIET_FROM || t < QUIET_UNTIL)) return "asleep"
        val dayStart = s.now.toLocalDate().atStartOfDay(s.now.zone).toInstant().toEpochMilli()
        if (history.count { it.at >= dayStart } >= MAX_PER_DAY) return "daily_cap"
        history.maxOfOrNull { it.at }?.let { if (nowMs - it < GLOBAL_COOLDOWN_MIN * 60_000L) return "cooldown" }
        same.maxOfOrNull { it.at }?.let { if (nowMs - it < PER_ACTION_COOLDOWN_MIN * 60_000L) return "repeat_cooldown" }
        return null
    }

    /** The best candidate that survives the gates, else silence with the gate named. */
    fun decide(s: Situation, history: List<DecisionRow>, id: String = UUID.randomUUID().toString()): Decision {
        val candidates =
            propose(s).sortedWith(compareByDescending<Candidate> { it.urgent }.thenByDescending { it.repeatMinutes != null }.thenByDescending { it.confidence })
        var firstReason: String? = null
        for (c in candidates) {
            val blocked = gate(c, s, history)
            if (blocked == null) return Decision(id, c.action, c.reasons, null, c.urgent)
            if (firstReason == null) firstReason = blocked
        }
        return Decision(id, DO_NOTHING, emptyList(), firstReason ?: "no_candidates", false)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2 else sorted[mid]
    }
}
