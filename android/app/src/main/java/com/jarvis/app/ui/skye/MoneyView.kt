package com.jarvis.app.ui.skye

import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Money
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * MONEY's numbers, worked out in code from the ledger on the phone (money sums stay exact code). What counts as spending
 * is [Money.isSpend], Brian's rule of 2026-10-29: tills, paybills and airtime always; a send above KSh 100, or a third
 * send to the same person in seven days. A one-off over ten days' budget is set aside, as on every other money line.
 */
data class MoneyView(
    /** What he can spend today and stay on course; null when nothing is known yet. */
    val safeToday: Int?,
    val balance: Int?,
    val fuliza: Int,
    val monthSpent: Int,
    val monthBudget: Int,
    /** Spending each day of this month so far, the 1st first. */
    val daily: List<Int>,
    val dayOfMonth: Int,
    val daysInMonth: Int,
    val comingUp: List<Coming>,
    val groups: List<DayGroup>,
    val known: Boolean,
    val explain: String,
    /** When the balance was last read; "" when it is from the last day. */
    val balanceAsOf: String = "",
    /** The daily target from his plan (v3 T3). */
    val target: Int = 0,
    /** Spent today, every payment (2026-11-24). */
    val todaySpent: Int = 0,
    /** Days left in the period with today, and what is left spread over them from tomorrow ("206 a day to Sat"). */
    val daysLeft: Int = 1,
    val endsLabel: String = "",
    /** How far over the period's budget, when it is (U4). */
    val over: Int = 0,
    /** "Saturday": the day the money runs out at this pace, or "" (T5). */
    val runsOut: String = "",
    /** Fewer than three days of money data: no pace claims yet (U3). */
    val learning: Boolean = false,
    val periodLabel: String = "This week",
    /** The day this money period began (when his money came in, once learned). */
    val periodStart: LocalDate? = null,
    /** What came in at the start of the period, and from whom, when learned from his pay-ins. */
    val cameIn: Int = 0,
    val source: String? = null,
    /** What he chose to save from it ([com.jarvis.app.sensors.MoneySavings]); null = not asked yet. */
    val savedChoice: Int? = null,
    /** Bills he pays on a rhythm, learned from the ledger ([com.jarvis.app.sensors.RecurringBills]). */
    val bills: List<com.jarvis.app.sensors.RecurringBill> = emptyList(),
    /** What is held back from safe-to-spend for bills due before the period ends. */
    val billsHeld: Int = 0,
    /** Money run from what he should save ([com.jarvis.app.sensors.MoneyCoach], 2026-12-01). */
    val coach: com.jarvis.app.sensors.MoneyCoach.Read? = null,
    /** What the period is called in a sentence: "week", "2 weeks", or "period" when learned from his pay-ins. */
    val periodNoun: String = "week",
    /** Saved this period (T6). */
    val saved: Int = 0,
) {
    data class Coming(val what: String, val note: String, val amount: String)

    data class DayGroup(val day: String, val net: String, val rows: List<Line>)

    data class Line(val name: String, val meta: String, val amount: String, val incoming: Boolean)

    val monthFraction: Float get() = if (monthBudget <= 0) 0f else (monthSpent.toFloat() / monthBudget).coerceIn(0f, 1f)
    val todayFraction: Float get() = dayOfMonth.toFloat() / daysInMonth

    companion object {
        /** Today's share of what the period had this morning: (left + spent today) ÷ days left with today. */
        fun todayShare(m: MoneyView): Int? = m.safeToday?.let { left -> (left + m.todaySpent) / m.daysLeft.coerceAtLeast(1) }

        /** HOME's money line: "KSh 16 left today", or "KSh 40 over today". */
        fun todayLine(m: MoneyView): String {
            // Today's money from the coach when it knows his usual day (2026-12-01).
            m.coach?.takeIf { it.usualDaily != null }?.let { c -> return if (c.todayLeft >= 0 || c.daysLeft <= 1) "KSh ${fmt(c.todayLeft.coerceAtLeast(0))}" else "KSh ${fmt(c.perDayAfter)}/day" }
            val share = todayShare(m) ?: return "—"
            val rest = share - m.todaySpent
            return if (rest >= 0) "KSh ${fmt(rest)}" else "−KSh ${fmt(-rest)}"
        }

        private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

        fun fmt(n: Number): String = "%,d".format(Locale.US, n.toLong())

        fun of(rows: List<LedgerRow>, budgets: Budgets, now: ZonedDateTime, comingExtra: List<Coming> = emptyList(), plan: com.jarvis.app.sensors.MoneyPlan = com.jarvis.app.sensors.MoneyPlan(), saving: (LocalDate) -> Int? = { null }): MoneyView {
            val zone = now.zone
            val today = now.toLocalDate()
            fun dateOf(r: LedgerRow): LocalDate = Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate()
            val reversed = Money.reversedCodes(rows)
            val oneOff = budgets.dailyKes * Money.ONE_OFF_MULTIPLE
            val counted = rows.filter { it.code !in reversed && Money.isSpend(it, rows) }
            // His money period (2026-12-01): from the day his money last came in, for his usual gap between arrivals
            // ([com.jarvis.app.sensors.MoneyPeriods]); his plan's own window until Skye has seen money come in a few times.
            // The same period the alerts count ([Money.summary]), so the page, HOME and the cards agree.
            val period = com.jarvis.app.sensors.MoneyPeriods.of(plan, rows, today, zone)
            // Held back from what is safe: what he chose to save from this money, and the bills he pays on a rhythm that
            // fall due before the period ends (2026-12-01: "a payment that's usually paid after a certain period … let
            // Skye learn that").
            val savedChoice = if (period.learned) saving(period.start) else null
            val bills = runCatching { com.jarvis.app.sensors.RecurringBills.learn(rows, today, zone) }.getOrDefault(emptyList())
            val dueBills = com.jarvis.app.sensors.RecurringBills.due(bills, today, period.end)
            val billsHeld = dueBills.sumOf { it.usualKes }
            val budgetPlan = plan.copy(budget = period.budget, setAside = plan.setAside + (savedChoice ?: 0) + billsHeld)
            val inPeriod = counted.filter { val d = dateOf(it); !d.isBefore(period.start) && !d.isAfter(today) }
            val periodSpent = inPeriod.sumOf { it.amountKes }.toInt()
            val daysLeft = period.daysLeft(today)
            val periodDays = period.days
            val periodDay = (java.time.temporal.ChronoUnit.DAYS.between(period.start, today) + 1).toInt()
            // The last seven days, oldest first (M4).
            val daily = (6 downTo 0).map { back -> val d = today.minusDays(back.toLong()); counted.filter { dateOf(it) == d }.sumOf { it.amountKes }.toInt() }
            val position = Money.position(rows)
            // A balance from more than a day ago is old news (M-Pesa alerts missed): it is said with its age (T2).
            val stale = position.balanceAt?.let { now.toInstant().toEpochMilli() - it > 24 * 3_600_000L } ?: false
            val asOf = position.balanceAt?.takeIf { stale }?.let { "as of " + Instant.ofEpochMilli(it).atZone(zone).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)) }.orEmpty()
            val safe = if (rows.isEmpty()) null else com.jarvis.app.sensors.MoneyPlan.left(budgetPlan, periodSpent)
            val over = com.jarvis.app.sensors.MoneyPlan.over(budgetPlan, periodSpent)
            // Runs out at this pace (T5): the day the period's money is gone at what the days so far averaged. Only with
            // three days of data (U3).
            val heardDays = rows.map(::dateOf).toSet().size
            val learning = heardDays < 3
            val pace = if (periodDay > 0) periodSpent.toDouble() / periodDay else 0.0
            val runsOut =
                if (learning || pace <= 0.0 || over > 0) "" else {
                    val leftKes = period.budget - budgetPlan.setAside - periodSpent
                    val day = today.plusDays((leftKes / pace).toLong())
                    if (day.isAfter(period.end)) "" else day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
                }
            val coming = buildList {
                // An overdraft loan repays itself from the next money in (T4): said, never a reminder to repay.
                if (position.fulizaOutstandingKes > 0.5) add(Coming("Loan auto-repay", "· when money comes in", "−" + fmt(position.fulizaOutstandingKes.toInt())))
                dueBills.forEach { b -> add(Coming(b.payee, "· every ${b.everyDays} days · due " + if (b.nextDue <= today) "now" else b.nextDue.format(DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)), "−" + fmt(b.usualKes))) }
                if ((savedChoice ?: 0) > 0) add(Coming("Saving", "· your choice from what came in", "−" + fmt(savedChoice ?: 0)))
                addAll(comingExtra)
            }
            val recent = rows.filter { !dateOf(it).isBefore(today.minusDays(6)) }.sortedByDescending { it.at }
            val groups =
                recent.groupBy(::dateOf).entries.sortedByDescending { it.key }.map { (d, list) ->
                    val lines =
                        list.map { r ->
                            val inc = r.direction == "in"
                            val kind =
                                when {
                                    r.code in reversed -> "Reversed"
                                    inc -> "Received"
                                    r.kind == "mshwari" -> "Savings · not spending"
                                    Money.isSpend(r, rows) -> "Spending"
                                    r.kind == "fuliza" || r.kind == "fuliza_repay" -> "Loan · not spending"
                                    else -> "Moved money · not spending"
                                }
                            Line(name(r), "$kind · " + Instant.ofEpochMilli(r.at).atZone(zone).format(CLOCK), (if (inc) "+" else "−") + fmt(r.amountKes.toInt()), inc)
                        }
                    val net = list.filter { it.code !in reversed }.sumOf { if (it.direction == "in") it.amountKes else -it.amountKes - (it.feeKes ?: 0.0) }.toInt()
                    DayGroup(if (d == today) "TODAY" else d.format(DAY).uppercase(), (if (net >= 0) "+" else "−") + fmt(kotlin.math.abs(net)), lines)
                }
            val unit = plan.period.unit
            val explain =
                buildString {
                    append("You set KSh ${fmt(plan.budget)} a $unit. ")
                    append(period.why())
                    append(" That makes KSh ${fmt(period.budget)} for these days; ${fmt(periodSpent)} is spent so far")
                    if (budgetPlan.setAside > 0) append(" and ${fmt(budgetPlan.setAside)} is held back (" + listOfNotNull(plan.setAside.takeIf { it > 0 }?.let { "${fmt(it)} you set aside" }, savedChoice?.takeIf { it > 0 }?.let { "${fmt(it)} you chose to save" }, billsHeld.takeIf { it > 0 }?.let { "${fmt(it)} for bills you pay every few days" }).joinToString(", ") + ")")
                    append(". What is left is yours to spend, $daysLeft day${if (daysLeft == 1) "" else "s"} with today. ")
                    append("Every payment counts, small sends too. Read from M-Pesa alerts on this phone; savings and loans don't count as spending.")
                    if (stale) append(" No M-Pesa alert has been read since the balance was; the next one corrects it.")
                }
            return MoneyView(
                safe, position.balanceKes?.toInt(), position.fulizaOutstandingKes.toInt(), periodSpent, period.budget, daily, periodDay, periodDays,
                coming, groups, rows.isNotEmpty(), explain, asOf,
                target = plan.dailyTarget, todaySpent = daily.lastOrNull() ?: 0, daysLeft = daysLeft,
                endsLabel = period.end.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH), over = over, runsOut = runsOut, learning = learning,
                periodLabel = if (period.learned) "Since " + period.start.format(DateTimeFormatter.ofPattern("EEE d", Locale.ENGLISH)) else when (plan.period) { com.jarvis.app.sensors.MoneyPlan.Period.DAY -> "Today"; com.jarvis.app.sensors.MoneyPlan.Period.MONTH -> "This month"; com.jarvis.app.sensors.MoneyPlan.Period.FORTNIGHT -> "These 2 weeks"; else -> "This week" },
                coach = if (rows.isEmpty()) null else runCatching { com.jarvis.app.sensors.MoneyCoach.read(rows, period, today, zone, savedChoice) }.getOrNull(),
                periodStart = period.start.takeIf { period.learned }, cameIn = period.cameIn, source = period.source, savedChoice = savedChoice, bills = bills, billsHeld = billsHeld,
                periodNoun = if (period.learned) "period" else when (plan.period) { com.jarvis.app.sensors.MoneyPlan.Period.DAY -> "day"; com.jarvis.app.sensors.MoneyPlan.Period.MONTH -> "month"; com.jarvis.app.sensors.MoneyPlan.Period.FORTNIGHT -> "2 weeks"; else -> "week" },
                saved = rows.filter { it.kind == "mshwari" && it.direction == "out" && !dateOf(it).isBefore(period.start) }.sumOf { it.amountKes }.toInt(),
            )
        }

        /** Who or what, as he would say it: the till's name, the person, "Airtime". */
        private fun name(r: LedgerRow): String {
            // Names in Title Case (v3 G3): M-Pesa writes payees in capitals.
            val who = r.counterparty?.trim()?.takeIf { it.isNotBlank() }?.let { n -> if (n == n.uppercase()) n.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } else n }
            return when (r.kind) {
                "airtime" -> "Airtime" + (who?.let { " · $it" } ?: "")
                "fuliza" -> "Fuliza"
                "fuliza_repay" -> "Fuliza repaid"
                "send" -> if (r.direction == "in") "From ${who ?: "someone"}" else "Sent to ${who ?: "someone"}"
                "deposit" -> "Deposit"
                "withdraw" -> "Withdrawn" + (who?.let { " · $it" } ?: "")
                else -> who ?: r.kind.replace('_', ' ').replaceFirstChar { it.uppercase() }
            }
        }
    }
}
