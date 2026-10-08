package com.jarvis.app.capture

import com.jarvis.app.brain.Errands
import com.jarvis.app.data.local.ErrandRow
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Milestone 3 of the repair notes (2026-10-07): scenarios K, L, M, N, S, and errands once per arrival. */
class TaskFixesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val today = LocalDate.of(2026, 10, 7)
    private val now = ZonedDateTime.of(2026, 10, 7, 10, 0, 0, 0, zone)

    @Test
    fun `L - remind me tomorrow at 4 is tomorrow 16 00, and the morning is said when meant`() {
        val c = CaptureParser.parse("remind me tomorrow at 4", today)!!
        assertEquals(CaptureKind.REMINDER, c.kind)
        assertEquals(today.plusDays(1), c.date)
        assertEquals(LocalTime.of(16, 0), c.time)
        assertEquals(LocalTime.of(4, 0), CaptureParser.parse("wake me at 4 in the morning", today)!!.time)
        assertEquals(LocalTime.of(9, 0), CaptureParser.parse("call the bank at 9", today)!!.time)
        assertEquals(LocalTime.of(21, 0), CaptureParser.parse("call mum at 9 tonight", today)!!.time)
        // Not a time: "in 4 days", "at 4pm" is still read the old way.
        assertEquals(LocalTime.of(16, 0), CaptureParser.parse("meet Davis at 4pm", today)!!.time)
    }

    @Test
    fun `M N S - delete that task, move that reminder to 6, not today`() {
        assertEquals(Edits.Edit.DeleteTask(""), Edits.parse("delete that task", today))
        assertEquals(Edits.Edit.DeleteTask("laundry"), Edits.parse("delete the task laundry", today))
        assertEquals(Edits.Edit.DeleteTask("kcb"), Edits.parse("remove kcb from my tasks", today))
        val move = Edits.parse("move that reminder to 6", today) as Edits.Edit.MoveReminder
        assertEquals(LocalTime.of(18, 0), move.time)
        assertEquals("", move.needle)
        // Named by when it is, moved to a day only: the time is kept (2026-10-08, from the drawer).
        val byWhen = Edits.parse("move tomorrow's game that's at 1:30pm to today", today) as Edits.Edit.MoveReminder
        assertEquals("game", byWhen.needle)
        assertEquals(today, byWhen.date)
        assertEquals(null, byWhen.time)
        assertEquals(today.plusDays(1), byWhen.fromDate)
        assertEquals(java.time.LocalTime.of(13, 30), byWhen.fromTime)
        val named = Edits.parse("move call mum to 7pm tomorrow", today) as Edits.Edit.MoveReminder
        assertEquals("call mum", named.needle)
        assertEquals(today.plusDays(1), named.date)
        assertEquals(Edits.Edit.NotToday(null), Edits.parse("not today", today))
        assertEquals(Edits.Edit.NotToday("revision"), Edits.parse("no revision today", today))
        assertEquals(Edits.Edit.NotToday("gym"), Edits.parse("skip gym today", today))
        assertNull(Edits.parse("buy bread", today))
    }

    @Test
    fun `K - remind me when I go to the market, and when I leave the house`() {
        val market = Errands.parse("remind me to buy bread when I go to the market", now)!!
        assertEquals("MARKET", market.place)
        assertEquals("Buy bread", market.title)
        val leave = Errands.parse("mini twists when I leave the house", now)!!
        assertEquals("LEAVE:HOME", leave.place)
        assertEquals("Mini twists", leave.title)
    }

    @Test
    fun `a leave errand fires once as he leaves, and an arrival errand once per arrival`() {
        val nowMs = now.toInstant().toEpochMilli()
        val leave = ErrandRow("1", "Mini twists", "LEAVE:HOME", null, null, nowMs - 3_600_000, null, null)
        // Still at home: nothing. Just left home: once.
        assertTrue(Errands.due(listOf(leave), "HOME", nowMs).isEmpty())
        val left = Errands.due(listOf(leave), "TOWN", nowMs, previous = "HOME", changedAt = nowMs - 5 * 60_000)
        assertEquals("you've just left home", left.single().second)
        assertTrue(Errands.due(listOf(leave.copy(nudgedAt = nowMs - 60_000)), "TOWN", nowMs, previous = "HOME", changedAt = nowMs - 5 * 60_000).isEmpty())
        // At the market: said once since he arrived, not again two hours on while he is still there.
        val bread = ErrandRow("2", "Buy bread", "MARKET", null, null, nowMs - 3_600_000, null, null)
        assertEquals(1, Errands.due(listOf(bread), "MARKET", nowMs, previous = "HOME", changedAt = nowMs - 10 * 60_000).size)
        assertTrue(Errands.due(listOf(bread.copy(nudgedAt = nowMs - 9 * 60_000)), "MARKET", nowMs + 3 * 3_600_000, previous = "HOME", changedAt = nowMs - 10 * 60_000).isEmpty())
    }
}
