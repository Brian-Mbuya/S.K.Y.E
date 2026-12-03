package com.jarvis.app.brain

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-02, EB1/CS/23, his COSC 451 CAT: the rep wrote "Tell the students to send the assignment here tooedna4@gmail.com"
 * at 20:12 and "submit today" at 20:15. Nothing was made. The unit is said nowhere in those lines; the day before, the
 * class rep had forwarded the lecturer's own line ("COSC 451 … edna saf: Good evening…").
 */
class SubmitTodayTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val units = setOf("COSC 451", "COSC 464", "COSC 428")
    private fun at(d: Int, h: Int, m: Int) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, zone)
    private fun line(who: String, text: String, whenAt: ZonedDateTime) = MessageReader.line("EB1/CS/23: $who", text, whenAt.toInstant().toEpochMilli())

    private val history =
        listOf(
            line("Silvia", "KENET Web Conference - Join Meeting: COSC 451 ADAV | edna saf: Good evening. We will have our class tomorrow online from 7am", at(1, 7, 7)),
            line("Silvia", "KENET Web Conference - Join Meeting: COSC 464 | Meeting Name: COSC 464", at(2, 14, 57)),
            line("~ Lekenipl", "Tell the students to send the assignment here tooedna4@gmail.com", at(2, 20, 12)),
        )

    @Test
    fun `submit today after the work line is due tonight, for the lecturer's unit, with where to send it`() {
        val d = ChatRead.due(line("~ Lekenipl", "submit today", at(2, 20, 15)), history, units, emptyList(), at(2, 20, 15))!!
        assertEquals("COSC 451", d.unit)
        assertEquals(LocalDateTime.of(2026, 12, 2, 23, 59), d.at)
        assertTrue(d.why, d.why.contains("tooedna4@gmail.com"))
    }

    @Test
    fun `an address with no named lecturer gives no unit from it`() {
        assertNull(ChatRead.unitByEmail(listOf("send it to someone99@gmail.com"), history, units))
    }
}
