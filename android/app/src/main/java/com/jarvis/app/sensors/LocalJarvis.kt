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
    /** Something real sets [wake] (his alarm, a class): only then is sleeping past it worth a nag. */
    val wakeFirm: Boolean = true,
    val lastInteractiveAt: Long? = null,
    /** His hand on the phone lately ([com.jarvis.app.brain.JarvisContext.upNow]); his lit screen alone is not him. */
    val upNow: Boolean = true,
    val nagsEnabled: Boolean = true,
    /** When he must leave for the next class today (the schedule's leave time), while that is still ahead. */
    val leaveAt: ZonedDateTime? = null,
    /** Assessments ahead, as (when, "COSC 472 CAT") — the planner's own list. */
    val assessments: List<Pair<java.time.LocalDateTime, String>> = emptyList(),
    /** Revision days judged lately, as (day, seen) ([com.jarvis.app.brain.Recurring.days]). */
    val revisionDays: List<Pair<java.time.LocalDate, Boolean>> = emptyList(),
    /** A sitting that counts for today's revision block has been seen already. */
    val revisionSeenToday: Boolean = false,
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
    const val BALANCE_FLOOR_KES = 200.0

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

    /** "Charge before you leave" is said in the hour before leaving, not earlier. */
    const val LEAVE_SOON_MIN = 60L

    /** A revision gap is looked for this many days ahead of a CAT or exam … */
    const val TEST_AHEAD_DAYS = 3L

    /** … over this many days before today, of which at least [TEST_MIN_JUDGED] were judged. */
    const val TEST_LOOKBACK_DAYS = 3L
    const val TEST_MIN_JUDGED = 2

    /** Said in the afternoon, while the evening can still be planned — once a day at most, by the per-action cooldown. */
    val TEST_SAY_FROM: LocalTime = LocalTime.of(16, 0)
    val TEST_SAY_UNTIL: LocalTime = LocalTime.of(20, 0)

    /** What is revised for — a CAT, an exam, a test, a quiz; not an assignment. */
    private val TESTED = Regex("\\b(CAT|exam|test|quiz)\\b", RegexOption.IGNORE_CASE)

    /**
     * How long a spoken nudge stays true enough to show (2026-09-23). At 09:06
     * the home still carried "Bedtime was 22:10 — 198 min ago. Phone down." —
     * said at 01:28, never answered, and kept because the card list was simply
     * "today's unanswered". A nag is re-said every few minutes while its
     * condition holds, so an old one means the condition is over; everything
     * else keeps for as long as its fact can be believed.
     */
    fun alertTtlMinutes(action: String): Long =
        when (action) {
            "SLEEP_NOW", "WIND_DOWN", "TAKE_A_BREAK" -> 30L
            "WAKE_UP" -> 40L
            "CHARGE_NOW" -> 45L
            "UNPLUG" -> 60L
            "CHARGE_OVERNIGHT" -> 90L
            "CHARGE_BEFORE_LEAVING" -> 60L
            "CAT_AT_RISK" -> 4 * 60L
            "UNUSUAL_DRAIN" -> 180L
            "FINANCIAL_WARNING" -> 12 * 60L
            else -> 120L
        }

    /** Still worth a card: said recently enough for its fact to hold. */
    fun alertFresh(action: String, atMillis: Long, nowMillis: Long): Boolean =
        nowMillis - atMillis in 0..(alertTtlMinutes(action) * 60_000L)

    /** What could be said right now. Usually nothing. */
    fun propose(s: Situation): List<Candidate> {
        val out = mutableListOf<Candidate>()
        s.battery?.let { out += battery(s, it) }
        out += screen(s)
        // Classes and budgets are interventions now (brain/Interventions.kt):
        // one state and one text for the screen, the notification and the
        // watch. What stays here is the balance floor — money he does not have.
        s.money?.let { out += balanceFloor(it) }
        revisionGap(s)?.let { out += it }
        if (s.nagsEnabled) out += routineNags(s)
        return out
    }

    /**
     * A CAT or exam in the next [TEST_AHEAD_DAYS] days, and no revision seen on
     * any of the recent days it was planned (2026-09-25). "Seen" is what the
     * phone can see — study apps, a long stay at the library — so the words say
     * "seen", and a stretch the phone could not see (fewer than [TEST_MIN_JUDGED]
     * judged days) says nothing. Said in the afternoon, so tonight's block can
     * still be for it; a sitting seen today already is enough.
     */
    private fun revisionGap(s: Situation): Candidate? {
        val t = s.now.toLocalTime()
        if (t < TEST_SAY_FROM || t >= TEST_SAY_UNTIL || s.revisionSeenToday) return null
        val today = s.now.toLocalDate()
        val (at, what) =
            s.assessments
                .filter { (a, w) -> TESTED.containsMatchIn(w) && a.toLocalDate().isAfter(today) && !a.toLocalDate().isAfter(today.plusDays(TEST_AHEAD_DAYS)) }
                .minByOrNull { it.first } ?: return null
        val recent = s.revisionDays.filter { (d, _) -> d.isBefore(today) && !d.isBefore(today.minusDays(TEST_LOOKBACK_DAYS)) }.distinctBy { it.first }
        if (recent.size < TEST_MIN_JUDGED || recent.any { it.second }) return null
        val days = java.time.temporal.ChronoUnit.DAYS.between(today, at.toLocalDate())
        val day = if (days == 1L) "tomorrow" else at.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
        return Candidate(
            "CAT_AT_RISK",
            if (days == 1L) 0.75 else 0.65,
            listOf(
                "$what $day at ${at.toLocalTime()}",
                "no revision seen on the last ${recent.size} days it was planned (study apps or the library)",
            ),
        )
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
        if (!s.routine.enabled) return emptyList()
        val out = mutableListOf<Candidate>()
        val t = s.now.toLocalTime()
        val bedtime = s.bedtime
        // Sleep: past bedtime and the screen is still lit. Every 15 minutes
        // until it goes dark — the good kind of nagging, his words.
        if (bedtime != null) {
            val sinceBed = minutesSince(bedtime, s.now)
            // From bedtime until he is up, across midnight: a 02:00 bedtime is not "passed" at 23:57.
            val inNight = RoutinePlanner.inWindow(t, bedtime, s.wake ?: LocalTime.of(4, 0))
            // Lit now — a screen gone dark is a phone put down, which is all this asks. Said as a word on that
            // screen, never the alarm page (NudgeNotifier): his timeout is "never", so a lit screen at 03:00 can be
            // a phone left on the desk beside a sleeper (2026-10-01: six alarm-stream chimes, 02:48–04:03).
            // And his hand on it (2026-10-09): lit is not used — his screen never sleeps, so "lit" nagged a sleeper.
            if (inNight && sinceBed in 0..300 && s.screenOn == true && s.upNow) {
                val label = if (sinceBed < 5) "Bedtime." else "Bedtime was ${bedtime} — $sinceBed min ago."
                val charger = if (s.battery?.charging == false) " Put it on the charger." else ""
                out += Candidate("SLEEP_NOW", 0.9, listOf("$label Phone down.$charger"), urgent = sinceBed >= 45, repeatMinutes = SLEEP_NAG_MIN)
            }
        }
        // Overnight charge: from the wind-down (his time, else an hour before bedtime) until morning —
        // a window, since after a late bedtime the wind-down itself is after midnight.
        val evening = RoutinePlanner.windDown(s.routine, bedtime)
        if (evening != null && RoutinePlanner.inWindow(t, evening, s.wake ?: LocalTime.of(7, 0))) {
            s.battery?.let { b ->
                if (!b.charging && b.pct < OVERNIGHT_CHARGE_BELOW_PCT) {
                    out += Candidate("CHARGE_OVERNIGHT", 0.7, listOf("${b.pct}% and not on the charger for the night"))
                }
            }
        }
        // Wake: twenty minutes past the wake time, the phone untouched since the night.
        // Only when something real set the wake — his alarm, a class: a free morning never nags him up
        // (2026-10-01; the first complaint was "asked to wake up at 5 when it knows I slept at 3").
        val wake = s.wake
        val last = s.lastInteractiveAt
        if (wake != null && last != null && s.wakeFirm) {
            val sinceWake = minutesSince(wake, s.now)
            val untouchedMin = (s.now.toInstant().toEpochMilli() - last) / 60_000L
            if (sinceWake in WAKE_GRACE_MIN..150 && untouchedMin >= 240 && s.screenOn != true) {
                out += Candidate("WAKE_UP", 0.95, listOf("Up. It is ${t.withSecond(0).withNano(0)}; you meant $wake."), urgent = true, repeatMinutes = WAKE_NAG_MIN)
            }
        }
        // Wind down: only when the user explicitly configured a time.
        s.routine.windDown?.let {
            val sinceWind = minutesSince(it, s.now)
            if (sinceWind in 0..20 && screenLit(s)) {
                out += Candidate("WIND_DOWN", 0.6, listOf("${it} — phone down, tomorrow ready"))
            }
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
        chargeBeforeLeaving(s, b)?.let { out += it }
        if (drain != null && drain > 0 && !b.charging && s.drainHistory.size >= DRAIN_BASELINE_READINGS) {
            val usual = median(s.drainHistory)
            if (usual > 0 && drain >= DRAIN_RATIO * usual) {
                val ratio = drain / usual
                out += Candidate("UNUSUAL_DRAIN", minOf(0.9, 0.6 + (ratio - DRAIN_RATIO) * 0.1), listOf("${drain.toInt()}%/hr today against your ${usual.toInt()}%/hr usual"))
            }
        }
        return out
    }

    /**
     * Anticipation (2026-09-24, §33): he leaves for class within the hour, from a
     * place he charges at, and at his usual drain the phone would be under
     * [CHARGE_BELOW_PCT] before his last class ends. Said once, while the charger
     * is still within reach — not at 18 % in the lecture hall. Rests on his own
     * drain history ([DRAIN_BASELINE_READINGS] days or more) and the timetable;
     * without them it says nothing.
     */
    private fun chargeBeforeLeaving(s: Situation, b: BatteryReading): Candidate? {
        if (b.charging || b.pct <= CHARGE_BELOW_PCT) return null // CHARGE_NOW speaks for that
        val leave = s.leaveAt ?: return null
        if (java.time.Duration.between(s.now, leave).toMinutes() !in 0..LEAVE_SOON_MIN) return null
        val place = s.place?.uppercase() ?: return null
        if (place !in s.knownSockets) return null
        if (s.drainHistory.size < DRAIN_BASELINE_READINGS) return null
        val usual = median(s.drainHistory).takeIf { it > 0 } ?: return null
        val until = classesToday(s).filter { it.end.isAfter(leave) }.maxOfOrNull { it.end } ?: return null
        val projected = (b.pct - usual * java.time.Duration.between(s.now, until).toMinutes() / 60.0).toInt()
        if (projected >= CHARGE_BELOW_PCT) return null
        val clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        return Candidate(
            "CHARGE_BEFORE_LEAVING",
            if (projected <= URGENT_BELOW_PCT) 0.8 else 0.7,
            listOf(
                "${b.pct}% now — at your usual ${usual.toInt()}%/hr about ${maxOf(projected, 0)}% by ${until.format(clock)}, when your last class ends",
                "you leave at ${leave.format(clock)}; the charger is here",
            ),
        )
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

    /** What he has after Fuliza, against a floor: money he does not have is said once. */
    private fun balanceFloor(m: MoneySummary): List<Candidate> {
        val have = m.position.effectiveKes ?: return emptyList()
        if (have >= BALANCE_FLOOR_KES) return emptyList()
        val reason =
            if (m.position.fulizaOutstandingKes > 0)
                "M-Pesa ${Money.format(maxOf(m.position.balanceKes ?: 0.0, 0.0))} with Fuliza ${Money.format(m.position.fulizaOutstandingKes)} owed" +
                    (m.position.fulizaDue?.let { " by $it" } ?: "")
            else "M-Pesa balance is ${Money.format(have)}, under ${Money.format(BALANCE_FLOOR_KES)}"
        return listOf(Candidate("FINANCIAL_WARNING", 0.85, listOf(reason)))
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
        if (c.action == "CHARGE_NOW") chargeHeld(same, s, nowMs)?.let { return it }
        c.repeatMinutes?.let { base ->
            // A nag: only its own repeat interval stands between it and the screen — an interval
            // that doubles with each "not now" in a row (nagEvery).
            val every = nagEvery(c, base, same, s, nowMs)
            if (same.any { nowMs - it.at < every * 60_000L }) return if (every > base) "nag_backoff" else "repeat_cooldown"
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

    /** A run of "not now"s further apart than this is a new episode: the nag starts at its own pace again. */
    const val NAG_EPISODE_MS = 6 * 60 * 60_000L

    /** The longest a backed-off nag waits. */
    const val NAG_MAX_MIN = 120L

    /**
     * How long this nag waits before it may speak again (2026-10-07). A week of real use: 114
     * charge nags and 74 sleep nags, every one he answered was "not now" — every quarter-hour
     * from 23:45 to 02:00. A dismissal is still not a stop (he asked for nags), but each one in
     * a row doubles the wait: 15 → 30 → 60 → 120 min. An unanswered nag keeps the base pace, a
     * battery that has fallen into a lower band starts the charge nag over, and so does a new
     * episode.
     */
    fun nagEvery(c: Candidate, base: Long, same: List<DecisionRow>, s: Situation, nowMs: Long): Long {
        val spoken = same.filter { it.spoke && nowMs - it.at < NAG_EPISODE_MS }.sortedByDescending { it.at }
        val streak = spoken.takeWhile { it.response == "dismissed" }.size
        if (streak == 0) return base
        if (c.action == "CHARGE_NOW" || c.action == "CHARGE_OVERNIGHT") {
            val last = spoken.first().reasons
            val then = Regex("""^(\d{1,3})%""").find(last.trim())?.groupValues?.get(1)?.toIntOrNull()
            val pct = s.battery?.pct
            if (then != null && pct != null && chargeBand(pct) > chargeBand(then)) return base
            // Now at a socket he uses, when the "not now" was said away from it: he can act now.
            val place = s.place?.uppercase()
            if (place != null && place in s.knownSockets.map { it.uppercase() } && !last.contains("you have charged at ${place.lowercase()} before")) return base
        }
        return minOf(base shl minOf(streak, 3), NAG_MAX_MIN).coerceAtLeast(base)
    }

    private fun chargeBand(p: Int) =
        when {
            p <= 5 -> 2
            p <= URGENT_BELOW_PCT -> 1
            else -> 0
        }

    /** How long "not now" to a charge nag holds, away from every socket he uses. */
    const val CHARGE_HOLD_MS = 2 * 60 * 60_000L

    /**
     * "Not now" to a charge nag, away from any socket he has charged at (2026-09-29: 23 charge nags
     * from 17:27 to 23:46, at 3–20 %, dismissed one after another — he had no charger). It is said
     * again the moment he is at a socket, when the battery crosses a lower band (10 %, 5 %), or two
     * hours on — never every quarter-hour to someone who cannot act on it. Unknown place counts as
     * away. Only a dismissal holds it: an unanswered nag keeps its own repeat.
     */
    private fun chargeHeld(same: List<DecisionRow>, s: Situation, nowMs: Long): String? {
        val last = same.filter { it.spoke }.maxByOrNull { it.at } ?: return null
        if (last.response != "dismissed" || nowMs - last.at >= CHARGE_HOLD_MS) return null
        // Twice "not now" in six hours holds it even at a socket (2026-12-01: ten charge nags in one day at home, 4-20 %,
        // most dismissed, every reward negative since October): only a lower band brings it back.
        val dismissedLately = same.count { it.response == "dismissed" && nowMs - it.at < 6 * 60 * 60_000L }
        val place = s.place?.uppercase()
        if (dismissedLately < 2 && place != null && place in s.knownSockets.map { it.uppercase() }) return null
        val then = Regex("""^(\d{1,3})%""").find(last.reasons.trim())?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val pct = s.battery?.pct ?: return null
        fun band(p: Int) = when {
            p <= 5 -> 2
            p <= URGENT_BELOW_PCT -> 1
            else -> 0
        }
        return if (band(pct) > band(then)) null else "dismissed_no_socket"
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
