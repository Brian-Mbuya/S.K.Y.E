package com.jarvis.app.ai

import com.jarvis.app.brain.CheckIns
import com.jarvis.app.brain.Fixtures
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.ui.Telemetry
import com.jarvis.app.watch.WatchState
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-08: the model reads messages in the background; check-ins; the readings on the screen. */
class BackgroundMindTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 8, 23, 0, 0, 0, zone)

    @Test
    fun `the model's reading is taken from the first JSON object, nulls as nulls`() {
        val out = MessageMind.parse("Sure! {\"kind\": \"event\", \"summary\": \"GDG talk tonight\", \"unit\": \"null\", \"title\": \"GDG talk\", \"date\": \"2026-10-08\", \"time\": \"20:30\", \"venue\": null, \"needs_reply\": false, \"confidence\": 0.7} hope that helps")!!
        assertEquals("event", out.kind)
        assertEquals("20:30", out.time)
        assertNull(out.unit)
        assertNull(MessageMind.parse("I think it is an event"))
    }

    @Test
    fun `only unplaced lines that say something, not yet read, are waiting`() {
        val at = now.toInstant().toEpochMilli()
        val msgs =
            listOf(
                HeardMessage("1", "c", "COSC 434 GROUP", "Isaac", "meeting moved to 8pm tomorrow", at - 1000, true, "FYI", ""),
                HeardMessage("2", "c", "COSC 434 GROUP", "Isaac", "lol", at - 900, true, "FYI", ""),
                HeardMessage("3", "c", "COSC 434 GROUP", "Isaac", "class at 10 tomorrow", at - 800, true, "CHANGE", "", via = "rules"),
                HeardMessage("4", "c", "COSC 434 GROUP", "Isaac", "deadline friday 5pm", at - 700, true, "FYI", "", modelAsked = true),
            )
        assertEquals(listOf("1"), MessageMind.waiting(msgs, at).map { it.id })
        val p = MessageMind.prompt(msgs[0], listOf(msgs[1]), listOf("COSC 434"), listOf("COSC 434 Mon 13:00-16:00"), zone)
        assertTrue(p.contains("Earlier lines:"))
        assertTrue(p.contains("meeting moved to 8pm tomorrow"))
    }

    @Test
    fun `did you do it - asked once after a habit, once after a task's due`() {
        val movie = RoutineItem("habit:watch_a_movie", "Watch a movie", now.withHour(21), now.withHour(22).withMinute(30), null)
        val cards = CheckIns.cards(now, listOf(movie), mapOf("COSC 464 CAT" to now.minusHours(2).toInstant().toEpochMilli()), emptySet())
        assertEquals(2, cards.size)
        assertEquals("Did you watch a movie?", cards[0].title)
        assertTrue(cards[1].title.startsWith("Done: COSC 464 CAT"))
        assertTrue(CheckIns.cards(now, listOf(movie), emptyMap(), cards.map { it.id }.toSet()).isEmpty())
    }

    @Test
    fun `the readings line and the week ahead`() {
        val w = Weather(0, 21.4, "partly cloudy", 14.0, 24.0, 70, 80, 13.0, 23.0, 20)
        val ctx = Fixtures.context(now, watch = WatchState(connected = true, stepsToday = 4210), slots = listOf(CachedSlot("f", "c", "COSC 451", "AI", 4, "07:00", "10:00", "BSR401", "Africa/Nairobi")))
        assertEquals("21° · RAIN 70% · 4,210 STEPS", Telemetry.line(ctx, w))
        assertEquals("Likely — 70% chance of rain in the next 3 hours. Carry an umbrella. It's 21° now.", w.rainAnswer())
        val week = Telemetry.week(ctx)
        assertTrue(week.any { it.label == "TOMORROW" && it.classes.single().startsWith("07:00 COSC 451") })
    }
}
