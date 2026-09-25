package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.RoutinePlanner
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recurring tasks from what was observed (§5.5): revision seen or not, how late,
 * how long, when — and that "when" goes back into the plan (§6).
 */
class RecurringTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 10, 6)
    private fun at(h: Int, m: Int, d: LocalDate = day) = d.atTime(h, m).atZone(zone)
    private fun ms(h: Int, m: Int, d: LocalDate = day) = at(h, m, d).toInstant().toEpochMilli()
    private val block = RoutineItem("revision", "Revision", at(19, 0), at(21, 0), null)
    private fun study(h: Int, m: Int, minutes: Int, d: LocalDate = day) =
        Session(SessionKind.STUDY, ms(h, m, d), ms(h, m, d) + minutes * 60_000L, 0.6, Provenance.OBSERVED, listOf("$minutes min in study apps"))

    @Test
    fun `a sitting near the block counts, a look or study hours before or after the day does not`() {
        val dayEnd = at(22, 0)
        val now = ms(22, 30)
        assertNull("a look", Recurring.studyFor(block, listOf(study(19, 10, 15)), dayEnd, now))
        assertNull("the afternoon is not this block", Recurring.studyFor(block, listOf(study(14, 0, 90)), dayEnd, now))
        assertNull("after the day ended", Recurring.studyFor(block, listOf(study(22, 10, 60)), dayEnd, now))
        val first = study(18, 20, 40)
        assertEquals(first, Recurring.studyFor(block, listOf(study(20, 0, 50), first), dayEnd, now))
    }

    @Test
    fun `a sat block is done, so the replan stops chasing it`() {
        val early = RoutineItem("revision", "Revision", at(17, 0), at(18, 30), null)
        val now = at(19, 0)
        // Unobserved, its passed window moves it into the evening.
        val chased = AdaptivePlan.replan(listOf(early), emptyList(), now, emptySet(), LocalTime.of(22, 0)).first.single()
        assertTrue(!chased.start.isBefore(now))
        // A sitting was seen, so it is done — and stays where it was.
        val today = Recurring.today(early, listOf(study(17, 20, 50)), at(22, 0), now.toInstant().toEpochMilli())!!
        assertNotNull(today.seen)
        val kept = AdaptivePlan.replan(listOf(early), emptyList(), now, setOfNotNull(Recurring.KEY_REVISION.takeIf { today.seen != null }), LocalTime.of(22, 0)).first.single()
        assertEquals(early.start, kept.start)
    }

    @Test
    fun `the verdict waits for the day to be done, then says what was seen`() {
        val today = Recurring.today(block, listOf(study(19, 18, 54)), at(22, 0), ms(23, 0))!!
        assertEquals(at(23, 0), today.judgeAt)
        assertNull(Recurring.verdict(today, ms(22, 30)))
        val (ref, v) = Recurring.verdict(today, ms(23, 5))!!
        assertEquals("revision:2026-10-06", ref)
        assertEquals(true, v["seen"])
        assertEquals(ms(19, 18), v["startedAt"])
        assertEquals(54, v["minutes"])
        // Nothing seen is a verdict too.
        assertEquals(false, Recurring.verdict(Recurring.today(block, emptyList(), at(22, 0), ms(23, 5))!!, ms(23, 5))!!.second["seen"])
        // A day end past midnight is read as 23:00, so the verdict is still today's.
        assertEquals(at(23, 50), Recurring.today(block, emptyList(), at(0, 30), ms(12, 0))!!.judgeAt)
        assertNull("no block, nothing to judge", Recurring.today(null, emptyList(), at(22, 0), ms(12, 0)))
        // A day the phone could not have seen a sitting (no usage access) is never judged "not seen".
        assertNull(Recurring.verdict(Recurring.today(block, emptyList(), at(22, 0), ms(23, 5), measurable = false)!!, ms(23, 5)))
    }

    private fun judged(i: Int, seenAt: Pair<Int, Int>?, minutes: Int = 50): EventRow {
        val d = day.plusDays(i.toLong())
        val context =
            mapOf(
                "key" to "revision", "plannedStart" to ms(19, 0, d), "seen" to (seenAt != null),
                "startedAt" to seenAt?.let { ms(it.first, it.second, d) }, "minutes" to seenAt?.let { minutes },
            )
        return EventRow(at = ms(23, 0, d), type = EventType.BLOCK_JUDGED, refId = "revision:$d", context = EventLog.json(context), outcome = null)
    }

    @Test
    fun `four days say nothing, a week gives the brief numbers from what was seen`() {
        assertNull(Recurring.habit((0 until 4).map { judged(it, 20 to 10) }, zone))
        val week = listOf(judged(0, 20 to 10, 50), judged(1, 20 to 25, 60), judged(2, null), judged(3, 20 to 0, 54), judged(4, 20 to 40, 45), judged(5, null), judged(6, 19 to 55, 58))
        val h = Recurring.habit(week, zone)!!
        assertEquals(5, h.started)
        assertEquals(7, h.decided)
        assertEquals("starts 70, 85, 60, 100, 55 min after the 19:00 plan", 70, h.startDelayMinutes)
        assertEquals(54, h.durationMinutes)
        assertEquals(LocalTime.of(19, 45) to LocalTime.of(21, 15), h.usualWindow)
        assertEquals(
            "Revision: seen on 5 of 7 planned days (study apps or the library), usually 70 min after the planned start, about 54 min, most often 19:45–21:15",
            Recurring.line(h),
        )
        // The same day judged twice counts once.
        assertEquals(7, Recurring.habit(week + judged(6, 19 to 55, 58), zone)!!.decided)
    }

    @Test
    fun `scattered sittings have no usual window`() {
        assertNull(Recurring.usualWindow(listOf(LocalTime.of(9, 0), LocalTime.of(13, 0), LocalTime.of(17, 0), LocalTime.of(21, 0))))
        assertNull("two is not a habit", Recurring.usualWindow(listOf(LocalTime.of(20, 0), LocalTime.of(20, 30))))
        // Three together out of seven: under half is not "usually".
        assertNull(Recurring.usualWindow(listOf(20, 21, 22).map { LocalTime.of(20, it) } + listOf(9, 11, 13, 15).map { LocalTime.of(it, 0) }))
    }

    @Test
    fun `the planner puts revision where he really revises, when that time is free`() {
        val routine = Routine(enabled = true, revisionMinutes = 90)
        assertEquals("the longest free stretch, from its start", LocalTime.of(9, 0), RoutinePlanner.revisionWindow(routine, emptyList(), day, zone, emptyList())!!.first)
        assertEquals(LocalTime.of(19, 45) to LocalTime.of(21, 0), RoutinePlanner.revisionWindow(routine, emptyList(), day, zone, emptyList(), preferred = LocalTime.of(19, 45)))
        // Supper at that time: back to the old rule rather than a squeezed sitting.
        val supper = listOf(LocalTime.of(19, 30) to LocalTime.of(20, 30))
        assertEquals(LocalTime.of(9, 0), RoutinePlanner.revisionWindow(routine, emptyList(), day, zone, supper, preferred = LocalTime.of(19, 45))!!.first)
        // Through the day's plan, the block says why it is there.
        val item = RoutinePlanner.day(routine, emptyList(), day, zone, revisionAt = LocalTime.of(19, 45)).single { it.key == "revision" }
        assertEquals(at(19, 45), item.start)
        assertEquals("when you usually revise", item.note)
    }
}
