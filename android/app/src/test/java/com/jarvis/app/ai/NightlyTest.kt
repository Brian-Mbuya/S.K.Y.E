package com.jarvis.app.ai

import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.Learner
import com.jarvis.app.brain.Questions
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.remote.ReflectProposal
import com.jarvis.app.sensors.UsageMark
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-13, Brian: "i hope skye is using the p4 … does it even process my stuff". Yesterday goes to the P4 as a
 * digest of the phone's own readings; what comes back is a card and a guess on Skye's questions, never a fact.
 */
class NightlyTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 10, 13)
    private fun ms(h: Int, m: Int = 0) = ZonedDateTime.of(day.atTime(h, m), zone).toInstant().toEpochMilli()
    private fun change(place: String, h: Int, m: Int) = EventRow(at = ms(h, m), type = EventType.PLACE_CHANGED, refId = place, context = null, outcome = null)

    @Test
    fun `yesterday as a digest - his stays with what was open, home stretches, body, chats, what Skye knows and does not`() {
        val changes = listOf(change("HOME", 0, 5), change("HILLSIDE", 16, 53), change("GYM", 18, 32), change("HOME", 19, 5))
        val marks = listOf(UsageMark(ms(17, 0), "com.google.android.apps.docs", true), UsageMark(ms(17, 40), "com.google.android.apps.docs", false), UsageMark(ms(20, 0), "com.activision.callofduty.shooter", true), UsageMark(ms(22, 0), "com.activision.callofduty.shooter", false))
        val facts = Learner.Facts(places = mapOf("HILLSIDE" to Learner.Fact(Learner.Purpose.STUDY, true, "you said so")))
        val d = Nightly.digest(day, zone, changes, marks, "classday", 4902, 83, 88, listOf(18 * 60 + 40 to 101, 20 * 60 to 117), 370, mapOf("GDG Core Team" to 23), facts, listOf("band:classday|LATE"))
        assertEquals("Tuesday 13 Oct 2026", d.day)
        assertEquals(listOf("HILLSIDE 16:53–18:32 99 {study=40}", "GYM 18:32–19:05 33 {}"), d.stays.map { "${it.place} ${it.start}–${it.end} ${it.minutes} ${it.apps}" })
        assertEquals(listOf("classday|MORNING", "classday|AFTERNOON", "classday|EVENING", "classday|LATE"), d.home.map { it.key })
        assertEquals(mapOf("game" to 59), d.home.single { it.key == "classday|EVENING" }.apps)
        assertEquals(117, d.peakPulse)
        assertEquals(mapOf("place:HILLSIDE" to "Studying"), d.known)
        assertEquals(listOf("band:classday|LATE"), d.open)
    }

    @Test
    fun `the P4's guess goes first on Skye's question, said, never taken as the answer`() {
        val q = Questions.Question("learn.place.KINGS", "You've spent 14 h at Kings over 7 days, mostly afternoons. What do you do there?", "", Questions.Kind.ONE, Learner.Purpose.entries.map { it.said })
        val g = Learner.withGuess(q, ReflectProposal("place:KINGS", "Hanging out", "game 55 min there"))
        assertEquals("You've spent 14 h at Kings over 7 days, mostly afternoons. Skye's guess: hanging out (game 55 min there). What do you do there?", g.ask)
        assertEquals("Hanging out", g.options.first())
        assertEquals(q.options.toSet(), g.options.toSet())
        // A guess outside the list changes nothing.
        assertEquals(q, Learner.withGuess(q, ReflectProposal("place:KINGS", "Partying")))
        assertEquals("place:KINGS", Nightly.keyOf("learn.place.KINGS"))
        assertEquals("band:classday|EVENING", Nightly.keyOf("learn.band.classday|EVENING"))
        assertNull(Nightly.keyOf("study.project"))
    }

    @Test
    fun `a day as the P4 read it is a card when it arrives, in the daytime, for the last three days`() {
        val read = Nightly.Read("2026-10-13", 0L, "You were at Hillside 16:53–18:32.")
        val morning = ZonedDateTime.of(2026, 10, 14, 7, 30, 0, 0, zone)
        val n = Nightly.notice(read, morning, awake = true, inClass = false)!!
        assertEquals("day:2026-10-13", n.key)
        assertEquals("Yesterday, as Skye saw it", n.title)
        assertEquals("You were at Hillside 16:53–18:32.", n.body)
        // The Dell read Tuesday on Thursday: still said, by its name.
        assertEquals("Tuesday, as Skye saw it", Nightly.notice(read, morning.plusDays(2).withHour(13), awake = true, inClass = false)!!.title)
        assertNull(Nightly.notice(read, morning.plusDays(4), awake = true, inClass = false))
        assertNull(Nightly.notice(read, morning.withHour(23), awake = true, inClass = false))
        assertNull(Nightly.notice(read.copy(summary = ""), morning, awake = true, inClass = false))
        assertNull(Nightly.notice(read, morning, awake = true, inClass = true))
        assertTrue(Nightly.notice(read, morning, awake = false, inClass = false) == null)
    }

    @Test
    fun `each finished day is queued once, up to a week back, oldest first, whatever the Dell is doing`() {
        val today = LocalDate.of(2026, 10, 17)
        // A fresh install: the week before goes out, so the P4 has a backlog at once.
        assertEquals((7L downTo 1L).map { today.minusDays(it) }, Nightly.toQueue(today) { false })
        // The Dell off since Tuesday: the days queued already wait in the outbox; only the new one is built.
        val queued = setOf(LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 11), LocalDate.of(2026, 10, 12), LocalDate.of(2026, 10, 13), LocalDate.of(2026, 10, 14), LocalDate.of(2026, 10, 15))
        assertEquals(listOf(LocalDate.of(2026, 10, 16)), Nightly.toQueue(today) { it in queued })
        // Today is never queued: it is not finished.
        assertTrue(Nightly.toQueue(today) { false }.none { it == today })
    }

    @Test
    fun `the phone keeps what the Dell read, and guesses come from its own copy`() {
        val row = com.jarvis.app.data.local.ReflectionRow("digest:2026-10-13", "2026-10-13", "You were at Kings.", "[{\"key\":\"place:KINGS\",\"value\":\"Hanging out\",\"because\":\"games 55 min there\"}]", "2026-10-14T09:00:00+00:00", "m", 5L)
        val read = Nightly.readOf(row)
        assertEquals("2026-10-13", read.day)
        assertEquals(ReflectProposal("place:KINGS", "Hanging out", "games 55 min there"), read.proposals.single())
    }
}
