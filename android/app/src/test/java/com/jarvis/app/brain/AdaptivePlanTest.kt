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
        assertTrue(revision.note!!, revision.note!!.contains("moved from 09:00"))
        // Short since 2026-10-08: where it came from; the class is said only because it shaped the move.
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

    @Test
    fun `a class running over pushes the revision it overlaps, now — not once its window has gone`() {
        // 16:00 revision after a 13:00–16:00 class; at 16:20 he is still in the room.
        val items = listOf(item("revision", 16, 0, 18, 0))
        val overrun = AdaptivePlan.Occupied(at(13, 0), at(16, 30), "COSC 464 ran over")
        val (out, moves) = AdaptivePlan.replan(items, listOf(afternoonClass), now = at(16, 20), doneKeys = emptySet(), dayEnd = LocalTime.of(22, 0), occupied = listOf(overrun))
        val revision = out.single()
        assertEquals(at(16, 30), revision.start)
        assertEquals(at(18, 30), revision.end) // the whole block, just later
        assertTrue(revision.note!!, revision.note!!.contains("COSC 464 ran over"))
        assertEquals(1, moves.size)
    }

    @Test
    fun `what is done, fixed, or not overlapped stays exactly where it was`() {
        val overrun = AdaptivePlan.Occupied(at(13, 0), at(16, 30), "COSC 464 ran over")
        val done = AdaptivePlan.replan(listOf(item("revision", 16, 0, 18, 0)), emptyList(), at(16, 20), setOf("revision"), LocalTime.of(22, 0), listOf(overrun))
        assertTrue(done.second.isEmpty())
        // The gym moves within the day too now (repair notes M2, 2026-10-07: "make gym replannable").
        val gym = AdaptivePlan.replan(listOf(item("gym", 16, 0, 17, 0)), emptyList(), at(16, 20), emptySet(), LocalTime.of(22, 0), listOf(overrun))
        assertEquals(at(16, 30), gym.first.single().start)
        // Something that is not flexible (supper) never moves.
        val supper = AdaptivePlan.replan(listOf(item("supper", 16, 0, 17, 0)), emptyList(), at(16, 20), emptySet(), LocalTime.of(22, 0), listOf(overrun))
        assertTrue(supper.second.isEmpty())
        val later = AdaptivePlan.replan(listOf(item("revision", 19, 0, 21, 0)), emptyList(), at(16, 20), emptySet(), LocalTime.of(22, 0), listOf(overrun))
        assertTrue(later.second.isEmpty())
        // An overrun that is already over displaces nothing.
        val past = AdaptivePlan.replan(listOf(item("revision", 16, 0, 18, 0)), emptyList(), at(16, 40), emptySet(), LocalTime.of(22, 0), listOf(overrun))
        assertTrue(past.second.isEmpty())
    }

    @Test
    fun `replanning never puts a flexible block on a fixed class`() {
        val overrun = AdaptivePlan.Occupied(at(10, 0), at(12, 10), "COSC 435 ran over")
        val classes = listOf(at(10, 0) to at(12, 0), at(13, 0) to at(16, 0))
        val (out, _) = AdaptivePlan.replan(listOf(item("revision", 12, 0, 13, 30)), classes, at(12, 5), emptySet(), LocalTime.of(22, 0), listOf(overrun))
        val r = out.single()
        for ((cs, ce) in classes) assertTrue("${r.start}–${r.end} overlaps $cs–$ce", !(r.start.isBefore(ce) && r.end!!.isAfter(cs)))
        assertEquals(at(16, 0), r.start)
    }

    @Test
    fun `a moved block does not land on supper`() {
        // 23 Sep: the missed 09:00 revision moved to 19:00 — on top of supper at 19:00.
        val supper = RoutineItem("supper", "Supper", at(19, 0), null, place = null)
        val items = listOf(item("revision", 9, 0, 11, 0), supper)
        val classes = listOf(at(13, 0) to at(16, 0), at(16, 0) to at(19, 0))
        val (out, _) = AdaptivePlan.replan(items, classes, now = at(13, 51), doneKeys = emptySet(), dayEnd = LocalTime.of(21, 30))
        val revision = out.first { it.key == "revision" }
        assertTrue("${revision.start}", !revision.start.isBefore(at(19, 45)))
        assertTrue("${revision.end}", !revision.end!!.isAfter(at(21, 30)))
    }
}
