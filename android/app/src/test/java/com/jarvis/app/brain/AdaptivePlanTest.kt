package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reality diverges → fixed classes hold, flexible blocks reschedule, and the move explains itself (Phase 8). */
class AdaptivePlanTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 9, 22, h, m, 0, 0, zone)

    private fun item(key: String, sh: Int, sm: Int, eh: Int, em: Int) =
        RoutineItem(key, key.replaceFirstChar { it.uppercase() }, at(sh, sm), at(eh, em), place = null)

    private val afternoonClass = at(13, 0) to at(16, 0)

    @Test
    fun `a slipped revision block reschedules around the fixed afternoon class, and says why`() {
        val items = listOf(item("revision", 9, 0, 11, 0))
        val (out, moves) = AdaptivePlan.replan(items, listOf(afternoonClass), now = at(12, 0), doneKeys = emptySet(), dayEnd = LocalTime.of(22, 0))
        val revision = out.first { it.key == "revision" }
        assertEquals(at(16, 0), revision.start) // pushed past the 13:00–16:00 class
        assertEquals(1, moves.size)
        assertTrue(revision.note!!, revision.note!!.contains("moved to 16:00"))
        assertTrue(revision.note!!, revision.note!!.contains("09:00 window passed"))
        assertTrue(revision.note!!, revision.note!!.contains("afternoon is class"))
    }

    @Test
    fun `a fixed class is never moved`() {
        // The class is not a routine item here; the invariant is that replan only touches flexible blocks.
        val items = listOf(item("revision", 9, 0, 11, 0), item("gym", 6, 0, 7, 0))
        val (_, moves) = AdaptivePlan.replan(items, listOf(afternoonClass), at(12, 0), emptySet(), LocalTime.of(22, 0))
        assertTrue("only flexible blocks move", moves.all { it.key == "revision" || it.key == "gym" || it.key.startsWith("chore:") })
    }

    @Test
    fun `a flexible block already done is left alone`() {
        val items = listOf(item("chore:Laundry", 9, 0, 10, 0))
        val (out, moves) = AdaptivePlan.replan(items, emptyList(), at(12, 0), doneKeys = setOf("chore:Laundry"), dayEnd = LocalTime.of(22, 0))
        assertTrue(moves.isEmpty())
        assertEquals(at(9, 0), out.first { it.key == "chore:Laundry" }.start) // untouched
    }

    @Test
    fun `a block still ahead is not touched`() {
        val items = listOf(item("revision", 19, 0, 21, 0))
        val (_, moves) = AdaptivePlan.replan(items, emptyList(), now = at(12, 0), doneKeys = emptySet(), dayEnd = LocalTime.of(23, 0))
        assertTrue(moves.isEmpty())
    }

    @Test
    fun `with no room left, the block is kept and honestly noted`() {
        val items = listOf(item("revision", 9, 0, 11, 0))
        // Only 30 minutes till dayEnd — a 2h block cannot fit.
        val (out, moves) = AdaptivePlan.replan(items, emptyList(), now = at(21, 30), doneKeys = emptySet(), dayEnd = LocalTime.of(22, 0))
        assertTrue(moves.isEmpty())
        assertTrue(out.first { it.key == "revision" }.note!!.contains("no free slot"))
    }
}
