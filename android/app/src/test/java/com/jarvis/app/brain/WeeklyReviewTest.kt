package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.local.LedgerRow
import com.jarvis.app.data.local.ScheduleChangeRow
import com.jarvis.app.data.local.WorkoutRow
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.SleepNight
import com.jarvis.app.ui.Commitment
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The week looked back on, from what the phone kept (2026-09-25). */
class WeeklyReviewTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    /** Sunday evening; the week just gone is Sun 4 – Sat 10 October. */
    private val now = ZonedDateTime.of(2026, 10, 11, 18, 0, 0, 0, zone)
    private val today = now.toLocalDate()

    private fun day(d: Int) = LocalDate.of(2026, 10, d)
    private fun ms(date: LocalDate, h: Int, m: Int = 0) = date.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private val slots =
        listOf(
            CachedSlot("s1", "c1", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", zone.id), // Tue
            CachedSlot("s2", "c2", "COSC 461", "AI", 2, "08:00", "10:00", "SRP R403", zone.id), // Wed
            CachedSlot("s3", "c3", "COSC 472", "Security", 3, "10:00", "12:00", "SRP R201", zone.id), // Thu
        )

    private fun state(id: String, at: Long, outcome: String?, state: String? = null) =
        EventRow(at = at, type = EventType.CLASS_STATE, refId = id, context = state?.let { EventLog.json(mapOf("state" to it)) }, outcome = outcome)

    private fun judged(date: LocalDate, seen: Boolean) =
        EventRow(
            at = ms(date, 23, 50),
            type = EventType.BLOCK_JUDGED,
            refId = "revision:$date",
            context = EventLog.json(mapOf("key" to Recurring.KEY_REVISION, "seen" to seen)),
            outcome = null,
        )

    private fun spend(code: String, date: LocalDate, kind: String, kes: Double, to: String? = null, direction: String = "out") =
        LedgerRow(code, ms(date, 12), kind, direction, kes, null, null, null, null, to)

    private fun inputs(
        classLog: List<EventRow> = emptyList(),
        blockLog: List<EventRow> = emptyList(),
        workouts: List<WorkoutRow> = emptyList(),
        routine: Routine = Routine(),
        ledger: List<LedgerRow>? = null,
        nights: List<SleepNight> = emptyList(),
        changes: List<ScheduleChangeRow> = emptyList(),
    ) = WeekInputs(zone, today, slots, changes, classLog, blockLog, workouts, routine, ledger, Budgets(150.0, 1000.0), nights)

    @Test
    fun `a class the phone never saw is not seen, not missed`() {
        val log =
            listOf(
                state("class:COSC 464:${day(6)}", ms(day(6), 15, 45), null, ClassState.RUNNING_LATE.name),
                state("class:COSC 464:${day(6)}", ms(day(6), 16, 5), "in_class", ClassState.IN_CLASS.name),
                state("class:COSC 461:${day(7)}", ms(day(7), 8, 20), "missed", ClassState.MISSED.name),
                // Thursday's COSC 472 left nothing in the log.
            )
        val week = WeeklyReview.classes(day(4), day(10), inputs(classLog = log))!!
        assertEquals(ClassWeek(attended = 1, missed = 1, skipped = 0, late = 1, unseen = 1, missedCodes = listOf("COSC 461")), week)

        // A class he accepted as cancelled was never on: nothing to see.
        val cancelled = ScheduleChangeRow(unit = "COSC 472", kind = ScheduleChange.Kind.CANCELLED.name, date = day(8).toString(), time = null, venue = null, source = "CS 4th Years", excerpt = "", confidence = 1.0, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)
        assertEquals(0, WeeklyReview.classes(day(4), day(10), inputs(classLog = log, changes = listOf(cancelled)))!!.unseen)

        // A week of nothing seen (a break, the phone off) has no class line at all.
        assertNull(WeeklyReview.classes(day(4), day(10), inputs()))
    }

    @Test
    fun `gym sessions against the days planned, revision against the days judged`() {
        val routine = Routine(enabled = true, gymDays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY))
        val workouts =
            listOf(
                WorkoutRow(day(5).toString(), "Push", 6, "0,1,2", "", ms(day(5), 18, 40), ms(day(5), 19, 35)),
                WorkoutRow(day(9).toString(), "Pull", 6, "0,1", "", ms(day(9), 18, 50), ms(day(9), 19, 40)),
                // Opened and never started: not a session.
                WorkoutRow(day(7).toString(), "Legs", 6, "", "", null, null),
            )
        assertEquals(BlockWeek(2, 3), WeeklyReview.gym(day(4), day(10), inputs(workouts = workouts, routine = routine)))

        val verdicts = listOf(judged(day(5), true), judged(day(6), false), judged(day(7), true), judged(day(7), true), judged(day(1), false))
        assertEquals("one verdict a day, inside the week", BlockWeek(2, 3), WeeklyReview.revision(day(4), day(10), inputs(blockLog = verdicts)))
        assertNull(WeeklyReview.revision(day(4), day(10), inputs()))
    }

    @Test
    fun `money counts what the budget counts, and a silent week has no money line`() {
        val ledger =
            listOf(
                spend("A1", day(5), "buygoods", 300.0, "Mama Mboga"),
                spend("A2", day(6), "send", 200.0, "John"),
                LedgerRow("R1", ms(day(6), 13), "reversal", "in", 200.0, null, null, null, null, "A2"),
                spend("A3", day(7), "paybill", 5000.0, "KPLC"),
                spend("A4", day(8), "fuliza", 80.0),
                spend("A5", day(20), "buygoods", 999.0), // another week
            )
        val week = WeeklyReview.money(day(4), day(10), inputs(ledger = ledger))!!
        assertEquals(300.0, week.spentKes, 0.01)
        assertEquals("shops" to 300.0, week.biggest)
        assertEquals(listOf("KPLC" to 5000.0), week.oneOffs)
        assertNull("no message that week", WeeklyReview.money(day(11).minusWeeks(3), day(11).minusWeeks(3).plusDays(6), inputs(ledger = ledger)))
        assertNull("reading M-Pesa is off", WeeklyReview.money(day(4), day(10), inputs(ledger = null)))
    }

    @Test
    fun `sleep needs three nights, dated by the morning`() {
        val n = { d: Int, min: Int -> SleepNight(day(d), LocalTime.of(23, 30), LocalTime.of(6, 30), min) }
        assertNull(WeeklyReview.sleep(day(4), day(10), inputs(nights = listOf(n(5, 400), n(6, 420)))))
        val week = WeeklyReview.sleep(day(4), day(10), inputs(nights = listOf(n(5, 400), n(6, 420), n(7, 380), n(8, 440), n(11, 600)), routine = Routine(enabled = true, sleepHours = 8.0)))!!
        assertEquals(SleepWeek(410, 4, 480), week)
        assertEquals("6 h 50", WeeklyReview.hours(410))
    }

    @Test
    fun `the one thing that moved is the biggest change with enough behind it`() {
        val last = WeekReview(day(4), day(10), ClassWeek(2, 2, 0, 0, 0, listOf("COSC 461")), null, BlockWeek(3, 3), MoneyWeek(1400.0, 1000.0, null, emptyList()), null)
        val before = WeekReview(day(4).minusWeeks(1), day(3), ClassWeek(4, 0, 0, 0, 0, emptyList()), null, BlockWeek(1, 3), MoneyWeek(1300.0, 1000.0, null, emptyList()), null)
        // Classes fell by half, revision rose by two thirds; spending moved by less than 15 % of the budget.
        assertEquals("revision seen on 3 of 3 days, up from 1 of 3 the week before", WeeklyReview.moved(last, before))
        // Small moves, or too little behind them, are not news.
        val thin = before.copy(classes = ClassWeek(1, 0, 0, 0, 0, emptyList()), revision = BlockWeek(3, 3), money = MoneyWeek(1350.0, 1000.0, null, emptyList()))
        assertNull(WeeklyReview.moved(last, thin))
        assertEquals(
            "spending KSh 1,400, KSh 500 more than the week before",
            WeeklyReview.moved(last.copy(classes = null, revision = null), before.copy(money = MoneyWeek(900.0, 1000.0, null, emptyList()))),
        )
    }

    @Test
    fun `the week ahead names each deadline, the fullest day and what others put in it`() {
        fun at(d: Int, h: Int) = day(d).atTime(h, 0).atZone(zone)
        val commitments =
            listOf(
                Commitment(Commitment.Kind.CLASS, "COSC 472", at(15, 8), at(15, 10), "SRP R201"),
                Commitment(Commitment.Kind.CLASS, "COSC 464", at(15, 11), at(15, 13), "SRP B01A"),
                Commitment(Commitment.Kind.DEADLINE, "COSC 472 CAT", at(15, 14), null, null),
                Commitment(Commitment.Kind.CLASS, "COSC 461", at(13, 8), at(13, 10), "SRP R403"),
                Commitment(Commitment.Kind.EVENT, "Dev Club briefing", at(14, 17), at(14, 18), null),
                Commitment(Commitment.Kind.EVENT, "Mum's birthday", at(16, 0), null, null, allDay = true),
                Commitment(Commitment.Kind.ROUTINE, "Gym — Push", at(12, 18), at(12, 19), null, key = "gym"),
                Commitment(Commitment.Kind.DEADLINE, "COSC 461 project", at(25, 23), null, null), // beyond the week
            )
        assertEquals(
            listOf(
                "COSC 472 CAT — Thursday 14:00",
                "Thursday is the fullest: 2 classes and a deadline",
                "Dev Club briefing — Wednesday 17:00",
            ),
            WeeklyReview.ahead(commitments, now),
        )
    }

    @Test
    fun `the review reads as a line and as lines, and shows on Sunday evening`() {
        val review =
            WeekReview(
                day(4), day(10),
                classes = ClassWeek(1, 1, 0, 1, 1, listOf("COSC 461")),
                gym = BlockWeek(2, 3),
                revision = BlockWeek(2, 3),
                money = MoneyWeek(300.0, 1000.0, "shops" to 300.0, listOf("KPLC" to 5000.0)),
                sleep = SleepWeek(410, 4, 480),
                moved = "revision seen on 2 of 3 days, up from 0 of 3 the week before",
                ahead = listOf("COSC 472 CAT — Thursday 14:00"),
            )
        assertEquals("Classes 1/2 · Gym 2/3 · Revision 2/3 · KSh 300/1,000 · Sleep 6 h 50", WeeklyReview.headline(review))
        assertEquals(
            listOf(
                "Classes: attended 1 of 2, late to 1; missed COSC 461 (1 not seen by the phone)",
                "Gym: 2 sessions of 3 planned",
                "Revision: seen on 2 of 3 planned days (study apps or the library)",
                "Spent KSh 300 of KSh 1,000 — most on shops (KSh 300); set apart: KSh 5,000 to KPLC",
                "Sleep: 6 h 50 a night over 4 nights (you aim for 8 h)",
                "Moved most: revision seen on 2 of 3 days, up from 0 of 3 the week before",
            ),
            WeeklyReview.lines(review),
        )
        assertTrue(WeeklyReview.isReviewTime(now.withHour(16)))
        assertFalse(WeeklyReview.isReviewTime(now.withHour(15).withMinute(59)))
        assertFalse(WeeklyReview.isReviewTime(now.plusDays(1)))
        assertTrue(WeekReview(day(4), day(10), null, null, null, null, null).empty)
    }

    @Test
    fun `the week ahead says when the money runs out inside it`() {
        fun out(code: String, d: Int, kes: Double, balance: Double? = null) = LedgerRow(code, ms(day(d), 12), "buygoods", "out", kes, null, balance, null, null, null)
        val days = listOf(100.0, 150.0, 200.0, 0.0, 250.0, 180.0, 120.0, 160.0)
        fun ledger(balance: Double) = days.mapIndexed { i, kes -> out("A$i", 3 + i, kes, balance.takeIf { i == days.lastIndex }) }
        assertEquals(
            "Money: at your usual KSh 155 a day, KSh 600 lasts to about Wednesday (8 days of M-Pesa).",
            WeeklyReview.runsOut(inputs(ledger = ledger(600.0)), now),
        )
        assertNull("it lasts the week", WeeklyReview.runsOut(inputs(ledger = ledger(2000.0)), now))
        assertNull("no ledger", WeeklyReview.runsOut(inputs(), now))
    }

    @Test
    fun `last week is the Sunday-to-Saturday before this one`() {
        val log = listOf(state("class:COSC 464:${day(6)}", ms(day(6), 16, 5), "in_class"), state("class:COSC 464:${day(1)}", ms(day(1), 16, 5), "missed"))
        val review = WeeklyReview.lastWeek(inputs(classLog = log), emptyList(), now)
        assertEquals(day(4), review.from)
        assertEquals(day(10), review.to)
        assertEquals(1, review.classes!!.attended)
        // This week so far: today (Sunday) has nothing decided yet.
        assertNull(WeeklyReview.thisWeek(inputs(classLog = log)).classes)
    }
}
