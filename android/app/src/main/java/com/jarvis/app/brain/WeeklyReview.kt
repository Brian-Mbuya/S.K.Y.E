package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Money
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.SleepNight
import com.jarvis.app.ui.Commitment
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** A week's classes, by what the phone saw of each: [unseen] ones are over and left no trace — not "missed". */
data class ClassWeek(val attended: Int, val missed: Int, val skipped: Int, val late: Int, val unseen: Int, val missedCodes: List<String>) {
    val decided: Int
        get() = attended + missed + skipped
}

/** A block over a week: [done] of [of] — gym sessions of the days planned, revision seen of the days judged. */
data class BlockWeek(val done: Int, val of: Int)

/** Spending the budget counts, the kind it mostly went on, and the one-offs set aside ([Money.ONE_OFF_MULTIPLE]). */
data class MoneyWeek(val spentKes: Double, val budgetKes: Double, val biggest: Pair<String, Double>?, val oneOffs: List<Pair<String, Double>>)

/** The watch's nights that ended in the week. */
data class SleepWeek(val averageMinutes: Int, val nights: Int, val targetMinutes: Int?)

/**
 * One week, looked back on: what was planned against what the phone saw. Every
 * part is null when there is nothing behind it — a week the watch was off has no
 * sleep line, not a zero.
 */
data class WeekReview(
    /** The Sunday it starts on — the week he budgets by ([Money.weekStart]). */
    val from: LocalDate,
    /** Its Saturday; or today, for the week still running. */
    val to: LocalDate,
    val classes: ClassWeek?,
    val gym: BlockWeek?,
    val revision: BlockWeek?,
    val money: MoneyWeek?,
    val sleep: SleepWeek?,
    /** The one measure that changed most against the week before — a comparison, never a cause. */
    val moved: String? = null,
    /** The coming week's pressure: deadlines, the heaviest day, what others put in it. */
    val ahead: List<String> = emptyList(),
) {
    val empty: Boolean
        get() = classes == null && gym == null && revision == null && money == null && sleep == null
}

/** What a week is read from — rows the context engine already holds. */
data class WeekInputs(
    val zone: ZoneId,
    val today: LocalDate,
    val slots: List<CachedSlot>,
    /** Accepted timetable changes, reaching back over the weeks asked about. */
    val changes: List<ScheduleChangeRow>,
    /** [EventType.CLASS_STATE] rows. */
    val classLog: List<EventRow>,
    /** The gym block's [EventType.INTERVENTION_STATE] rows and the [EventType.BLOCK_JUDGED] verdicts. */
    val blockLog: List<EventRow>,
    val workouts: List<WorkoutRow>,
    val routine: Routine,
    /** Null when reading M-Pesa is off: then there is no money line at all. */
    val ledger: List<LedgerRow>?,
    val budgets: Budgets,
    val nights: List<SleepNight>,
)

/**
 * The weekly review (2026-09-25) — JARVIS's "report", not a lecture.
 *
 * Sunday evening, the week just gone against its plan: classes attended, gym
 * sessions, revision seen, spending against the budget, sleep; the one thing
 * that moved most against the week before; and the pressure in the week ahead.
 * Everything is read from what the phone already keeps — the class log, the
 * gym block's states, the revision verdicts ([Recurring]), the M-Pesa ledger,
 * the watch's nights. Nothing is asked of him, and nothing is scored: a number
 * with nothing behind it is left out, a class the phone never saw is "not
 * seen", and a change between weeks is said as a change, never as a reason.
 *
 * Pure Kotlin: the same rows always give the same review.
 */
object WeeklyReview {
    /** Sunday from this hour the review is on the home screen. */
    const val SHOW_FROM_HOUR = 16

    /** Nights needed for a sleep average. */
    const val MIN_NIGHTS = 3

    /** Decided classes (or judged days) each week before their rates are compared. */
    const val MIN_COMPARED = 3

    /** Moves smaller than these are noise, not news. */
    const val MIN_RATE_MOVE = 0.2
    const val MIN_SPEND_MOVE = 0.15
    const val MIN_SLEEP_MOVE_MINUTES = 20

    private val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** The Sunday that starts the week holding [date]. */
    fun weekOf(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))

    /** Sunday evening: when the week just gone is worth a line on the home screen. */
    fun isReviewTime(now: ZonedDateTime): Boolean = now.dayOfWeek == DayOfWeek.SUNDAY && now.hour >= SHOW_FROM_HOUR

    /**
     * The last complete week, with what moved against the week before it and
     * the pressure in the week ahead ([commitments] from now on, the one list
     * every surface reads).
     */
    fun lastWeek(i: WeekInputs, commitments: List<Commitment>, now: ZonedDateTime): WeekReview {
        val from = weekOf(i.today).minusWeeks(1)
        val last = week(from, from.plusDays(6), i)
        val before = week(from.minusWeeks(1), from.minusDays(1), i)
        return last.copy(moved = moved(last, before), ahead = ahead(commitments, now) + listOfNotNull(runsOut(i, now)))
    }

    /** The money, when at his usual pace it runs out inside the coming week ([Money.runway]). */
    fun runsOut(i: WeekInputs, now: ZonedDateTime): String? {
        val r = i.ledger?.let { Money.runway(it, now, i.budgets) } ?: return null
        if (r.days >= 7) return null
        return "Money: " + Money.runwayLine(r, now.toLocalDate()).replaceFirstChar { it.lowercase() }
    }

    /** The week so far, up to today. */
    fun thisWeek(i: WeekInputs): WeekReview = week(weekOf(i.today), i.today, i)

    fun week(from: LocalDate, to: LocalDate, i: WeekInputs): WeekReview =
        WeekReview(from, to, classes(from, to, i), gym(from, to, i), revision(from, to, i), money(from, to, i), sleep(from, to, i))

    private fun days(from: LocalDate, to: LocalDate): List<LocalDate> = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()

    /**
     * Each class the timetable (with his accepted changes) held in the week, and
     * any other the log followed, by what became of it. A day not yet over is
     * counted only for what is already decided.
     */
    fun classes(from: LocalDate, to: LocalDate, i: WeekInputs): ClassWeek? {
        val log = i.classLog.filter { it.type == EventType.CLASS_STATE && it.refId?.startsWith("class:") == true }.groupBy { it.refId!! }
        val planned =
            days(from, to).flatMap { d ->
                ClassChanges.apply(i.slots, d, i.changes)
                    .filter { it.weekday == d.dayOfWeek.value - 1 && !it.id.startsWith("event:") }
                    .map { "class:${it.courseCode}:$d" }
            }
        val logged = log.keys.filter { id -> dateOf(id)?.let { !it.isBefore(from) && !it.isAfter(to) } == true }
        var attended = 0
        var missed = 0
        var skipped = 0
        var late = 0
        var unseen = 0
        val missedCodes = mutableListOf<String>()
        for (id in (planned + logged).distinct()) {
            val rows = log[id].orEmpty()
            val outcomes = rows.mapNotNull { it.outcome }.toSet()
            when {
                // He said it never happened: not a class he had, so not one he missed.
                "cancelled" in outcomes -> Unit
                "in_class" in outcomes || "completed" in outcomes -> {
                    attended++
                    if (rows.any { EventFields.string(it, "state") == ClassState.RUNNING_LATE.name }) late++
                }
                "missed" in outcomes -> {
                    missed++
                    missedCodes += id.removePrefix("class:").substringBeforeLast(':')
                }
                "skipped" in outcomes -> skipped++
                dateOf(id)?.isBefore(i.today) == true -> unseen++
            }
        }
        return ClassWeek(attended, missed, skipped, late, unseen, missedCodes.distinct()).takeIf { it.decided > 0 }
    }

    /** "class:COSC 434:2026-09-21" → its date. */
    private fun dateOf(id: String): LocalDate? = runCatching { LocalDate.parse(id.substringAfterLast(':')) }.getOrNull()

    /**
     * Gym sessions started in the week, of the days his routine planned one —
     * a day counts once it is over, or once today's block is decided.
     */
    fun gym(from: LocalDate, to: LocalDate, i: WeekInputs): BlockWeek? {
        val sessions = i.workouts.count { w -> w.startedAt != null && runCatching { LocalDate.parse(w.date) }.getOrNull()?.let { !it.isBefore(from) && !it.isAfter(to) } == true }
        val decided = i.blockLog.filter { it.refId?.startsWith("routine:gym:") == true && it.outcome != null }.mapNotNull { it.refId?.removePrefix("routine:gym:") }.toSet()
        val planned =
            if (!i.routine.enabled || i.routine.gymDays.isEmpty()) 0
            else days(from, minOf(to, i.today)).count { d -> d.dayOfWeek in i.routine.gymDays && (d.isBefore(i.today) || d.toString() in decided) }
        if (planned == 0 && sessions == 0) return null
        return BlockWeek(sessions, planned)
    }

    /** Revision seen, of the days it was planned and could be judged ([Recurring.verdict]). */
    fun revision(from: LocalDate, to: LocalDate, i: WeekInputs): BlockWeek? {
        val judged =
            i.blockLog
                .filter { it.type == EventType.BLOCK_JUDGED && EventFields.string(it, "key") == Recurring.KEY_REVISION }
                .distinctBy { it.refId }
                .filter { r -> r.refId?.let { dateOf(it) }?.let { !it.isBefore(from) && !it.isAfter(to) } == true }
        if (judged.isEmpty()) return null
        return BlockWeek(judged.count { EventFields.string(it, "seen") == "true" }, judged.size)
    }

    /**
     * What the budget counts, as [Money.summary] counts it: spend, less what
     * was reversed, with the one-offs named apart. A week with no M-Pesa message
     * at all has no money line — silence is not zero spending.
     */
    fun money(from: LocalDate, to: LocalDate, i: WeekInputs): MoneyWeek? {
        val ledger = i.ledger ?: return null
        val start = from.atStartOfDay(i.zone).toInstant().toEpochMilli()
        val end = to.plusDays(1).atStartOfDay(i.zone).toInstant().toEpochMilli()
        if (ledger.none { it.at in start until end }) return null
        val reversed = Money.reversedCodes(ledger)
        val oneOffAbove = i.budgets.dailyKes * Money.ONE_OFF_MULTIPLE
        val spend = ledger.filter { Money.isSpend(it, ledger) && it.code !in reversed && it.at in start until end }
        val counted = spend.filter { it.amountKes < oneOffAbove }
        val biggest = counted.groupBy { it.kind }.mapValues { (_, rows) -> rows.sumOf { it.amountKes } }.maxByOrNull { it.value }?.let { spentOn(it.key) to it.value }
        val oneOffs = spend.filter { it.amountKes >= oneOffAbove }.sortedByDescending { it.amountKes }.map { (it.counterparty ?: spentOn(it.kind)) to it.amountKes }
        return MoneyWeek(counted.sumOf { it.amountKes }, i.budgets.weeklyKes, biggest, oneOffs)
    }

    /** The watch's nights that ended in the week; none said on fewer than [MIN_NIGHTS]. */
    fun sleep(from: LocalDate, to: LocalDate, i: WeekInputs): SleepWeek? {
        val nights = i.nights.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }
        if (nights.size < MIN_NIGHTS) return null
        return SleepWeek(nights.map { it.minutes }.average().roundToInt(), nights.size, i.routine.sleepHours?.let { (it * 60).roundToInt() })
    }

    /**
     * The measure that changed most against the week before, when one changed
     * enough to be news; each is compared only when both weeks have enough
     * behind them.
     */
    fun moved(last: WeekReview, before: WeekReview): String? {
        val moves = mutableListOf<Pair<Double, String>>()
        val ca = last.classes
        val cb = before.classes
        if (ca != null && cb != null && ca.decided >= MIN_COMPARED && cb.decided >= MIN_COMPARED) {
            val ra = ca.attended.toDouble() / ca.decided
            val rb = cb.attended.toDouble() / cb.decided
            if (abs(ra - rb) >= MIN_RATE_MOVE) moves += abs(ra - rb) to "classes attended ${ca.attended} of ${ca.decided}, ${way(ra > rb)} from ${cb.attended} of ${cb.decided} the week before"
        }
        val ga = last.gym
        val gb = before.gym
        if (ga != null && gb != null && ga.done != gb.done) {
            val scale = maxOf(ga.of, gb.of, 1).toDouble()
            moves += abs(ga.done - gb.done) / scale to "gym: ${sessions(ga.done)}, ${way(ga.done > gb.done)} from ${gb.done} the week before"
        }
        val va = last.revision
        val vb = before.revision
        if (va != null && vb != null && va.of >= MIN_COMPARED && vb.of >= MIN_COMPARED) {
            val ra = va.done.toDouble() / va.of
            val rb = vb.done.toDouble() / vb.of
            if (abs(ra - rb) >= MIN_RATE_MOVE) moves += abs(ra - rb) to "revision seen on ${va.done} of ${va.of} days, ${way(ra > rb)} from ${vb.done} of ${vb.of} the week before"
        }
        val ma = last.money
        val mb = before.money
        if (ma != null && mb != null && ma.budgetKes > 0) {
            val change = ma.spentKes - mb.spentKes
            if (abs(change) >= MIN_SPEND_MOVE * ma.budgetKes) {
                moves += abs(change) / ma.budgetKes to "spending ${Money.format(ma.spentKes)}, ${Money.format(abs(change))} ${if (change > 0) "more" else "less"} than the week before"
            }
        }
        val sa = last.sleep
        val sb = before.sleep
        if (sa != null && sb != null && abs(sa.averageMinutes - sb.averageMinutes) >= MIN_SLEEP_MOVE_MINUTES) {
            val change = sa.averageMinutes - sb.averageMinutes
            moves += abs(change) / 60.0 to "sleep ${hours(sa.averageMinutes)} a night, ${abs(change)} min ${if (change > 0) "more" else "less"} than the week before"
        }
        return moves.maxByOrNull { it.first }?.second
    }

    /**
     * The week ahead's pressure: each deadline, the day that holds the most when
     * it holds three or more, and the timed events others put in it.
     */
    fun ahead(commitments: List<Commitment>, now: ZonedDateTime): List<String> {
        val until = now.toLocalDate().plusDays(7).atStartOfDay(now.zone)
        val week = commitments.filter { it.kind != Commitment.Kind.ROUTINE && !it.start.isBefore(now) && it.start.isBefore(until) }
        val lines = mutableListOf<String>()
        for (d in week.filter { it.kind == Commitment.Kind.DEADLINE }.sortedBy { it.start }) lines += "${d.title} — ${dayAndTime(d, now)}"
        val load = week.filter { it.kind == Commitment.Kind.CLASS || it.kind == Commitment.Kind.DEADLINE || (it.kind == Commitment.Kind.EVENT && !it.allDay) }
        val heaviest = load.groupBy { it.start.withZoneSameInstant(now.zone).toLocalDate() }.entries.maxWithOrNull(compareBy<Map.Entry<LocalDate, List<Commitment>>> { it.value.size }.thenByDescending { it.key })
        if (heaviest != null && heaviest.value.size >= 3) lines += "${dayName(heaviest.key, now)} is the fullest: ${count(heaviest.value)}"
        for (e in week.filter { it.kind == Commitment.Kind.EVENT && !it.allDay }.sortedBy { it.start }.take(3)) lines += "${e.title} — ${dayAndTime(e, now)}"
        return lines
    }

    /** The home screen's line: each measure as done/of. */
    fun headline(r: WeekReview): String =
        listOfNotNull(
            r.classes?.let { "Classes ${it.attended}/${it.decided}" },
            r.gym?.let { if (it.of > 0) "Gym ${it.done}/${it.of}" else "Gym ${it.done}" },
            r.revision?.let { "Revision ${it.done}/${it.of}" },
            r.money?.let { "KSh ${"%,.0f".format(it.spentKes)}/${"%,.0f".format(it.budgetKes)}" },
            r.sleep?.let { "Sleep ${hours(it.averageMinutes)}" },
        ).joinToString(" · ")

    /** The week looked back on, one line per measure with what it rests on, then what moved most; [WeekReview.ahead] is apart. */
    fun lines(r: WeekReview): List<String> {
        val out = mutableListOf<String>()
        r.classes?.let { c ->
            out +=
                buildString {
                    append("Classes: attended ${c.attended} of ${c.decided}")
                    if (c.late > 0) append(", late to ${c.late}")
                    if (c.missedCodes.isNotEmpty()) append("; missed ${c.missedCodes.joinToString(", ")}")
                    if (c.skipped > 0) append("; skipped ${c.skipped}")
                    if (c.unseen > 0) append(" (${c.unseen} not seen by the phone)")
                }
        }
        r.gym?.let { g -> out += if (g.of > 0) "Gym: ${sessions(g.done)} of ${g.of} planned" else "Gym: ${sessions(g.done)}" }
        r.revision?.let { v -> out += "Revision: seen on ${v.done} of ${v.of} planned days (study apps or the library)" }
        r.money?.let { m ->
            out +=
                buildString {
                    append("Spent ${Money.format(m.spentKes)} of ${Money.format(m.budgetKes)}")
                    m.biggest?.takeIf { m.spentKes > 0 }?.let { (on, kes) -> append(" — most on $on (${Money.format(kes)})") }
                    if (m.oneOffs.isNotEmpty()) append("; set apart: " + m.oneOffs.take(3).joinToString(", ") { (to, kes) -> "${Money.format(kes)} to $to" })
                }
        }
        r.sleep?.let { s -> out += "Sleep: ${hours(s.averageMinutes)} a night over ${s.nights} nights" + (s.targetMinutes?.let { " (you aim for ${hours(it)})" } ?: "") }
        r.moved?.let { out += "Moved most: $it" }
        return out
    }

    /** What an M-Pesa kind was spent on, in his words. */
    fun spentOn(kind: String): String =
        when (kind) {
            "buygoods" -> "shops"
            "paybill" -> "paybills"
            "send" -> "sending"
            "withdraw" -> "cash"
            "airtime" -> "airtime"
            else -> kind
        }

    fun hours(minutes: Int): String = if (minutes % 60 == 0) "${minutes / 60} h" else "${minutes / 60} h ${"%02d".format(minutes % 60)}"

    private fun way(up: Boolean) = if (up) "up" else "down"

    private fun sessions(n: Int) = if (n == 1) "1 session" else "$n sessions"

    private fun dayName(date: LocalDate, now: ZonedDateTime): String =
        when (date) {
            now.toLocalDate() -> "Today"
            now.toLocalDate().plusDays(1) -> "Tomorrow"
            else -> date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        }

    private fun dayAndTime(c: Commitment, now: ZonedDateTime): String {
        val at = c.start.withZoneSameInstant(now.zone)
        val day = dayName(at.toLocalDate(), now)
        return if (c.allDay) day else "$day ${at.format(CLOCK)}"
    }

    /** "3 classes and a deadline". */
    private fun count(items: List<Commitment>): String {
        val classes = items.count { it.kind == Commitment.Kind.CLASS }
        val deadlines = items.count { it.kind == Commitment.Kind.DEADLINE }
        val events = items.count { it.kind == Commitment.Kind.EVENT }
        return listOfNotNull(
            classes.takeIf { it > 0 }?.let { if (it == 1) "1 class" else "$it classes" },
            deadlines.takeIf { it > 0 }?.let { if (it == 1) "a deadline" else "$it deadlines" },
            events.takeIf { it > 0 }?.let { if (it == 1) "an event" else "$it events" },
        ).let { parts -> if (parts.size <= 1) parts.joinToString("") else parts.dropLast(1).joinToString(", ") + " and " + parts.last() }
    }
}
