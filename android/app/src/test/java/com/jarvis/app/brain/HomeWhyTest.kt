package com.jarvis.app.brain

import com.jarvis.app.capture.Checklists
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-13, Brian: "ask why am in the house for so long … like maybe gaming, sick day, sleeping … so ask and adjust
 * and learn appropriately", and "add a checklist option when creating a task".
 */
class HomeWhyTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 13, 14, 0, 0, 0, zone)
    private val ms = now.toInstant().toEpochMilli()

    @Test
    fun `asked after hours at home, in the day, once`() {
        val since = ms - 5 * 3_600_000L
        assertTrue(HomeWhy.shouldAsk(since, now, awake = true, answeredToday = false))
        assertFalse(HomeWhy.shouldAsk(since, now, awake = true, answeredToday = true))
        assertFalse(HomeWhy.shouldAsk(ms - 2 * 3_600_000L, now, awake = true, answeredToday = false))
        assertFalse(HomeWhy.shouldAsk(since, now.withHour(22), awake = true, answeredToday = false))
        assertFalse(HomeWhy.shouldAsk(since, now, awake = false, answeredToday = false))
    }

    @Test
    fun `the guess reads what the phone sees`() {
        assertEquals(HomeWhy.Reason.GAMING, HomeWhy.guess(HomeWhy.Signals(foregroundApp = "com.konami.pesam"), emptyList(), "free", 14).first)
        assertEquals(HomeWhy.Reason.GAMING, HomeWhy.guess(HomeWhy.Signals(topToday = "eFootball" to 140), emptyList(), "free", 14).first)
        assertEquals(HomeWhy.Reason.UNWELL, HomeWhy.guess(HomeWhy.Signals(restingPulse = 98, usualResting = 84, stepsToday = 600), emptyList(), "free", 14).first)
        assertEquals(HomeWhy.Reason.RESTING, HomeWhy.guess(HomeWhy.Signals(lastNightMinutes = 257, usualNightMinutes = 414), emptyList(), "free", 14).first)
        assertEquals(HomeWhy.Reason.STUDYING, HomeWhy.guess(HomeWhy.Signals(foregroundApp = "com.google.android.apps.docs"), emptyList(), "free", 14).first)
        assertEquals(HomeWhy.Reason.STAYING_IN, HomeWhy.guess(HomeWhy.Signals(), emptyList(), "free", 14).first)
    }

    @Test
    fun `twice the same answer on the same kind of day is his habit`() {
        val history = listOf(
            HomeWhy.Answer("2026-10-06", 0, "GAMING", "free", 15),
            HomeWhy.Answer("2026-10-08", 0, "GAMING", "free", 13),
            HomeWhy.Answer("2026-10-09", 0, "BUSY", "class day", 14),
        )
        val (r, why) = HomeWhy.guess(HomeWhy.Signals(), history, "free", 14)
        assertEquals(HomeWhy.Reason.GAMING, r)
        assertTrue(why, why.contains("2 times"))
        // A class day is not a free day.
        assertEquals(HomeWhy.Reason.STAYING_IN, HomeWhy.guess(HomeWhy.Signals(), history, "class day", 14).first)
    }

    @Test
    fun `his answer bends the offers`() {
        fun answer(r: HomeWhy.Reason) = HomeWhy.Answer(now.toLocalDate().toString(), ms, r.name, "free", 14)
        // Unwell: nothing today.
        assertTrue(HomeWhy.holds(answer(HomeWhy.Reason.UNWELL), "walk", ms + 6 * 3_600_000L))
        // Gaming: two hours, then offers again.
        assertTrue(HomeWhy.holds(answer(HomeWhy.Reason.GAMING), "gym", ms + 60 * 60_000L))
        assertFalse(HomeWhy.holds(answer(HomeWhy.Reason.GAMING), "gym", ms + 3 * 3_600_000L))
        // Staying in: no going out today, but the rest stands.
        assertTrue(HomeWhy.holds(answer(HomeWhy.Reason.STAYING_IN), "walk", ms + 5 * 3_600_000L))
        assertFalse(HomeWhy.holds(answer(HomeWhy.Reason.STAYING_IN), "rest", ms))
        assertFalse(HomeWhy.holds(null, "walk", ms))
        // The question carries the guess first, and all six answers.
        val q = HomeWhy.ask(ms - 5 * 3_600_000L, now, HomeWhy.Reason.GAMING to "eFootball for 2h20 today", "HOME")
        assertEquals(InterventionAction.GAMING, q.actions.first())
        assertEquals(6, q.actions.size)
        assertTrue(q.body, q.body.contains("eFootball"))
        assertEquals(HomeWhy.Reason.UNWELL, HomeWhy.Reason.of("unwell"))
    }

    @Test
    fun `not today, said the way the command menu shows it`() {
        val d = LocalDate.of(2026, 10, 13)
        assertEquals(com.jarvis.app.capture.Edits.Edit.NotToday("word:walk"), com.jarvis.app.capture.Edits.parse("not today walk", d))
        assertEquals(com.jarvis.app.capture.Edits.Edit.NotToday("gym"), com.jarvis.app.capture.Edits.parse("not today gym", d))
        assertEquals(com.jarvis.app.capture.Edits.Edit.NotToday(null), com.jarvis.app.capture.Edits.parse("not today", d))
        assertEquals(com.jarvis.app.capture.Edits.Edit.NotToday("revision"), com.jarvis.app.capture.Edits.parse("skip revision today", d))
    }

    @Test
    fun `a task typed with a list is a task with a checklist`() {
        assertEquals("pack for Nairobi" to listOf("charger", "ID", "two shirts"), Checklists.parse("pack for Nairobi: charger, ID and two shirts"))
        assertEquals("shopping" to listOf("milk", "bread", "eggs"), Checklists.parse("shopping:\n- milk\n- bread\n- eggs"))
        // A time, a reply and a single item are not lists.
        assertNull(Checklists.parse("meeting at 10:30"))
        assertNull(Checklists.parse("reply to Kevin: see you, at 4"))
        assertNull(Checklists.parse("note: buy milk"))
        assertEquals("1/3", Checklists.progress(listOf(Checklists.Item("a", true), Checklists.Item("b"), Checklists.Item("c"))))
    }
}
