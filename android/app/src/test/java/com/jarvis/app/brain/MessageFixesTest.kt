package com.jarvis.app.brain

import com.jarvis.app.notifications.ProvenanceBook
import com.jarvis.app.notifications.Source
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Milestone 4 of the repair notes (2026-10-07): scenarios O, P, W and X. */
class MessageFixesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val tuesday = ZonedDateTime.of(2026, 10, 6, 20, 30, 0, 0, zone)
    private val ms = tuesday.toInstant().toEpochMilli()

    @Test
    fun `O - the same meeting from three groups is one event, a different one is not`() {
        assertTrue(EventIdentity.same("Group meeting (online) at 20:30", ms, "Online meeting at 20:30", ms))
        assertTrue(EventIdentity.same("GDG Core Team session · https://meet.google.com/fez-dtxv-wqu", ms, "Online session · https://meet.google.com/fez-dtxv-wqu", ms + 10 * 60_000))
        assertTrue(EventIdentity.same("GDG Core Team kickoff", ms, "GDG kickoff session", ms))
        // Two links are two meetings; two subjects are two meetings; another evening is another meeting.
        assertFalse(EventIdentity.same("Session · https://meet.google.com/aaa-bbbb-ccc", ms, "Session · https://zoom.us/j/123", ms))
        assertFalse(EventIdentity.same("COSC 434 group meeting", ms, "Rotaract fellowship", ms))
        assertFalse(EventIdentity.same("Online meeting at 20:30", ms, "Online meeting at 20:30", ms + 24 * 60 * 60_000L))
    }

    @Test
    fun `P - a reminder read off a message says the group, who, and their words, and every group it came from`(): Unit = runBlocking {
        val f = File.createTempFile("prov", ".json").also { it.delete() }
        val book = ProvenanceBook(f)
        // Kept three days from "now": the test's own clock, not the wall's (it failed once the 6th was 3 days gone).
        book.add("Online session at 20:30 · https://meet.google.com/x", ms, Source("GDG Core Team 26/27", "Isaac Kahura", ms - 3_600_000, "TECH TRACKS KICKOFF TODAY 8:30pm"), nowMs = ms)
        book.add("Online session at 20:30", ms + 60_000, Source("GDG Chuka Main", "Osborne", ms - 3_000_000, "Join us tonight 8:30"), nowMs = ms)
        val p = book.of("Online session at 20:30", ms)!!
        assertEquals(2, p.sources.size)
        val line = book.line(p)
        assertTrue(line, line.startsWith("From Isaac Kahura in GDG Core Team 26/27: “TECH TRACKS"))
        assertTrue(line, line.endsWith("also in GDG Chuka Main"))
        f.delete()
    }

    @Test
    fun `W - asleep at 05 00, an unconfirmed change for the 07 00 class waits for his wake`() {
        val asleep = Assessed(AttentionState.UNAVAILABLE, 0.8, Provenance.INFERRED, listOf("asleep"))
        val fiveAm = tuesday.withHour(5).withMinute(0)
        val rumour = Proposal("CHANGE", Urgency.URGENT, unconfirmed = true, actBy = fiveAm.withHour(6).withMinute(30), asleep = true)
        assertEquals(Verdict.WAIT, Policy.decide(rumour, asleep, wakeAt = fiveAm.withHour(6)).verdict)
        // Acting is due before he would wake: it rings.
        assertEquals(Verdict.ACT, Policy.decide(rumour, asleep, wakeAt = fiveAm.withHour(7)).verdict)
        // Confirmed: it rings, asleep or not.
        assertEquals(Verdict.ACT, Policy.decide(rumour.copy(unconfirmed = false), asleep, wakeAt = fiveAm.withHour(6)).verdict)
    }

    @Test
    fun `X - a class he is plainly not at does not silence the phone`() {
        val classTime = tuesday.withHour(10).withMinute(30)
        val windows = listOf(ClassQuiet.Window(classTime.withHour(10).withMinute(0).toInstant().toEpochMilli(), classTime.withHour(13).toInstant().toEpochMilli()))
        fun ctx(place: String, ageMin: Long = 3) =
            Fixtures.context(classTime, place = place).copy(
                situation = SituationReader.read(classTime, place, "wifi", classTime.minusMinutes(ageMin).toInstant().toEpochMilli(), emptyList(), emptyList(), null, false),
            )
        val now = classTime.toInstant().toEpochMilli()
        assertTrue(ClassQuiet.asLived(windows, ctx("HOME"), now).isEmpty())
        assertEquals(windows, ClassQuiet.asLived(windows, ctx("LECTURE_HALL"), now))
        assertEquals(windows, ClassQuiet.asLived(windows, ctx("LIBRARY"), now))
        // A stale place keeps the timetable's word.
        assertEquals(windows, ClassQuiet.asLived(windows, ctx("HOME", ageMin = 120), now))
    }
}
