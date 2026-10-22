package com.jarvis.app.ai

import com.jarvis.app.brain.Fixtures
import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** J.A.R.V.I.S.'s manners (the JARVIS bench, 2026-10-22): social lines answered at once, with his own facts. */
class MannerTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    // Thursday 22 October 2026; Friday has COSC 451 at 07:00.
    private val slots = listOf(CachedSlot("f", "c", "COSC 451", "AI", 4, "07:00", "10:00", "BSL303", zone.id), CachedSlot("t", "c", "COSC 435", "SE", 3, "13:00", "16:00", "BSL303", zone.id))

    @Test
    fun `social lines are told apart from everything else`() {
        assertEquals(Manner.Kind.THANKS, Manner.kind("Thanks Skye!"))
        assertEquals(Manner.Kind.THANKS, Manner.kind("asante sana"))
        assertEquals(Manner.Kind.HOW_ARE_YOU, Manner.kind("how are you"))
        assertEquals(Manner.Kind.TIRED, Manner.kind("I'm so tired"))
        assertEquals(Manner.Kind.GOOD_NIGHT, Manner.kind("goodnight"))
        assertEquals(Manner.Kind.GOOD_NIGHT, Manner.kind("I'm going to bed"))
        assertEquals(Manner.Kind.JOKE, Manner.kind("tell me a joke"))
        assertEquals(Manner.Kind.WHO, Manner.kind("who are you?"))
        // A task, a question about his day, a place: not manners.
        assertNull(Manner.kind("thanks giving card for mum"))
        assertNull(Manner.kind("what's next"))
        assertNull(Manner.kind("I'm at the library"))
        assertNull(Manner.kind("remind me to thank Kevin"))
    }

    @Test
    fun `the replies carry his facts, never invented ones`() {
        val now = ZonedDateTime.of(2026, 10, 22, 10, 30, 0, 0, zone)
        val ctx = Fixtures.context(now, slots = slots, battery = BatteryReading(0, 74, false)).copy(sleepNights = listOf(SleepNight(LocalDate.of(2026, 10, 22), LocalTime.of(1, 36), LocalTime.of(6, 40), 304)))
        assertEquals("All systems running, sir: phone at 74%, the watch out of reach, nothing on fire. And you?", Manner.reply(Manner.Kind.HOW_ARE_YOU, ctx, "Next: COSC 435 at 13:00."))
        val tired = Manner.reply(Manner.Kind.TIRED, ctx, "Next: COSC 435 at 13:00.")
        assertTrue(tired, tired.startsWith("You slept 5h 4m last night, short of what you need.") && tired.contains("2 hours 30 minutes"))
        val night = Manner.reply(Manner.Kind.GOOD_NIGHT, ctx.copy(now = now.withHour(23)), "")
        assertEquals("Good night, sir. Tomorrow starts with COSC 451 at 7 am.", night)
        assertTrue(Manner.reply(Manner.Kind.JOKE, ctx, "").isNotBlank())
    }
}
