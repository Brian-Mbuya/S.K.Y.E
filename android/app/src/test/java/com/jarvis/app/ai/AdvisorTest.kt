package com.jarvis.app.ai

import com.jarvis.app.brain.Fixtures
import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reasoning Jarvis does for the small model (2026-10-08): options worked out, with their reasons. */
class AdvisorTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val evening = ZonedDateTime.of(2026, 10, 7, 18, 0, 0, 0, zone)

    private fun item(key: String, h: Int, m: Int, minutes: Long?) =
        RoutineItem(key, key.replaceFirstChar { it.uppercase() }, evening.withHour(h).withMinute(m), minutes?.let { evening.withHour(h).withMinute(m).plusMinutes(it) }, null)

    @Test
    fun `free time is what the plan leaves between now and bed`() {
        val ctx = Fixtures.context(evening, bedtime = LocalTime.of(23, 30), routineToday = listOf(item("rotaract", 19, 0, 120), item("supper", 21, 15, null)))
        val w = Advisor.freeWindows(ctx)
        assertEquals("18:00", "%02d:%02d".format(w[0].start.hour, w[0].start.minute))
        assertEquals(60L, w[0].minutes)
        // After Rotaract, around supper, until bed.
        assertTrue(w.any { it.start.hour == 21 && it.start.minute == 0 && it.end.hour == 21 && it.end.minute == 15 } || w.any { it.start.hour == 21 && it.start.minute == 45 })
        assertEquals("Free today: 18:00–19:00, 21:45–23:30.", Advisor.direct(ctx, "when am I free?"))
    }

    @Test
    fun `gym or revise - a CAT tomorrow and an hour free makes it revision`() {
        val cat = CachedAssessment("a1", "COSC 435", "cat", "CAT 1", LocalDate.of(2026, 10, 8).toString(), "13:00", null)
        val ctx = Fixtures.context(evening, place = "HOME", bedtime = LocalTime.of(23, 30)).copy(deadlines = listOf(cat))
        val ranked = Advisor.choose(ctx, "should I go to the gym or revise?")!!
        assertEquals("revise", ranked.first().what)
        assertTrue(ranked.first().why, ranked.first().why.contains("due in 1 day"))
    }

    @Test
    fun `sleep wins past bedtime after a short night`() {
        val late = evening.withHour(23).withMinute(50)
        val ctx = Fixtures.context(late, place = "HOME", bedtime = LocalTime.of(23, 0)).copy(sleepNights = listOf(SleepNight(LocalDate.of(2026, 10, 7), LocalTime.of(2, 10), LocalTime.of(7, 0), 290)))
        val ranked = Advisor.choose(ctx, "should I sleep or revise")!!
        assertEquals("sleep", ranked.first().what)
        assertEquals("Sleep", Advisor.options(ctx).first().what)
    }

    @Test
    fun `not a choice is not worked out`() {
        assertNull(Advisor.choose(Fixtures.context(evening), "who is the president of Kenya?"))
        assertTrue(Advisor.workOut(Fixtures.context(evening), "who is the president of Kenya?").isEmpty())
        assertNotNull(Advisor.workOut(Fixtures.context(evening, bedtime = LocalTime.of(23, 0)), "what should I do now?").firstOrNull())
    }

    @Test
    fun `what mattered in the chats leads with changes and events, and leaves chatter out`() {
        val at = evening.toInstant().toEpochMilli()
        val msgs =
            listOf(
                HeardMessage("1", "c", "GDG Chuka Main", "kelly", "Boychild amejam", at - 3000, true, "NOISE", "chatter"),
                HeardMessage("2", "c", "COSC 434 GROUP WORK", "Isaac", "meeting moved to 8pm", at - 2000, true, "CHANGE", "Group meeting moved to 20:00"),
                HeardMessage("3", "c", "Davis", null, "When are you free?", at - 1000, false, "ASK", "Davis asked when you're free"),
            )
        val lines = BrainTools.importantMessages(msgs, at - 10_000, zone)
        assertEquals(2, lines.size)
        assertTrue(lines[0].contains("[change]"))
        assertTrue(lines.none { it.contains("Boychild") })
    }
}
