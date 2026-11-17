package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One record of what Skye did, in her own words, with an Undo that takes the act off the list (2026-11-16). */
class SkyeLogTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 11, 16)
    private fun at(h: Int, m: Int = 0) = day.atTime(h, m).atZone(zone)
    private fun ms(h: Int, m: Int = 0) = at(h, m).toInstant().toEpochMilli()

    private fun acted(id: String, h: Int, line: String, from: String = SkyeLog.FROM_PLAN, undo: String? = id): EventRow {
        val u = if (undo != null) ",\"undo\":\"$undo\"" else ""
        return EventRow(at = ms(h), type = EventType.SKYE_ACTED, refId = id, context = "{\"line\":\"$line\",\"from\":\"$from\"$u}", outcome = "acted")
    }

    private fun undone(id: String, h: Int) = EventRow(at = ms(h), type = EventType.SKYE_UNDONE, refId = id, context = null, outcome = "undone")

    @Test
    fun sheSpeaksInTheFirstPersonWithTheReason() {
        assertEquals("I planned Email the lecturer for 15:00. Due tomorrow.", SkyeLog.planned("Email the lecturer", at(15), "due tomorrow"))
        assertEquals("I moved Laundry to 16:30.", SkyeLog.planned("Laundry", at(16, 30), "", moved = true))
        assertEquals("I took COSC 434 off Tue 17 Nov. Mercy said so.", SkyeLog.applied("CANCELLED", "COSC 434", "Tue 17 Nov", null, null, "Mercy"))
        assertEquals("I moved COSC 434 to 14:00 on Tue 17 Nov. The class group said so.", SkyeLog.applied("MOVED", "COSC 434", "Tue 17 Nov", "14:00", null, "someone"))
        assertEquals("I changed COSC 434's room to S303. Mercy said so.", SkyeLog.applied("VENUE", "COSC 434", "Tue 17 Nov", null, "S303", "Mercy"))
        assertEquals("I capped today at KSh 300, as you asked. The pace alerts follow it.", SkyeLog.capped(300.0))
        assertEquals("I pulled tonight's bed to 22:30, as you asked. Wind-down moves with it.", SkyeLog.bedEarlier(java.time.LocalTime.of(22, 30)))
    }

    @Test
    fun theListIsTodayNewestFirstOneLinePerThing() {
        val rows = listOf(
            acted("plan:t1", 9, "I planned Laundry for 10:00."),
            acted("plan:t1", 11, "I moved Laundry to 16:30."),
            acted("change:7", 10, "I took COSC 434 off Tue 17 Nov. Mercy said so.", SkyeLog.FROM_MESSAGES),
            EventRow(at = ms(9) - 86_400_000L, type = EventType.SKYE_ACTED, refId = "plan:old", context = "{\"line\":\"I planned Old for 09:00.\"}", outcome = "acted"),
        )
        val log = SkyeLog.of(rows, day, zone)
        assertEquals(listOf("plan:t1", "change:7"), log.map { it.id })
        assertEquals("I moved Laundry to 16:30.", log.first().line)
        assertEquals("11:00", log.first().clock(zone))
        assertEquals(SkyeLog.FROM_MESSAGES, log[1].from)
    }

    @Test
    fun anUndoTakesTheActOffTheListUntilSheActsAgain() {
        val rows = listOf(acted("plan:t1", 9, "I planned Laundry for 10:00."), undone("plan:t1", 10))
        assertTrue(SkyeLog.of(rows, day, zone).isEmpty())
        val again = rows + acted("plan:t1", 12, "I planned Laundry for 17:00.")
        assertEquals("I planned Laundry for 17:00.", SkyeLog.of(again, day, zone).single().line)
    }

    @Test
    fun anActIsHerLineForTwoHoursThenSheIsCalm() {
        val log = SkyeLog.of(listOf(acted("plan:t1", 9, "I planned Laundry for 10:00.")), day, zone)
        assertEquals("plan:t1", SkyeLog.recent(log, ms(10, 30))?.id)
        assertNull(SkyeLog.recent(log, ms(11, 30)))
        assertNull(SkyeLog.recent(emptyList(), ms(10)))
    }

    @Test
    fun theRingSaysWhatToLookAtFirst() {
        assertEquals(SkyeMood.CALM, SkyeMood.of(0, pressing = false, actedRecently = false, nextUnconfirmed = false))
        assertEquals(SkyeMood.UNSURE, SkyeMood.of(0, pressing = false, actedRecently = false, nextUnconfirmed = true))
        assertEquals(SkyeMood.ACTED, SkyeMood.of(0, pressing = false, actedRecently = true, nextUnconfirmed = true))
        assertEquals(SkyeMood.NEEDS_YOU, SkyeMood.of(1, pressing = false, actedRecently = true, nextUnconfirmed = true))
        assertEquals(SkyeMood.NEEDS_YOU, SkyeMood.of(0, pressing = true, actedRecently = false, nextUnconfirmed = false))
    }
}
