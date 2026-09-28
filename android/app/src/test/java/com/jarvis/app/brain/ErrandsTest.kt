package com.jarvis.app.brain

import com.jarvis.app.data.local.ErrandRow
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tasks for a place or a window, and places from Maps (2026-09-28). */
class ErrandsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val monday = ZonedDateTime.of(2026, 9, 28, 10, 0, 0, 0, zone)

    @Test
    fun `a task for a place is read however he says it`() {
        for (line in listOf("when in town: buy bread", "In town - buy bread", "buy bread when I'm in town", "buy bread in town")) {
            val e = Errands.parse(line, monday)
            assertNotNull(line, e)
            assertEquals(line, "Buy bread", e!!.title)
            assertEquals(line, "TOWN", e.place)
        }
        assertEquals("LIBRARY", Errands.parse("at the library: return the SDLC book", monday)!!.place)
        // His own places count too.
        assertEquals("CHURCH", Errands.parse("give the offering envelope at church", monday, setOf("CHURCH"))!!.place)
        // Not a place he has: an ordinary task, left to the capture parser.
        assertNull(Errands.parse("meet Kelvin in LT2", monday))
        assertNull(Errands.parse("buy bread", monday))
    }

    @Test
    fun `a task for a window is read too`() {
        val week = Errands.parse("renew my ID this week", monday)!!
        assertEquals("Renew my ID", week.title)
        assertEquals(ZonedDateTime.of(2026, 10, 4, 23, 59, 0, 0, zone).toInstant().toEpochMilli(), week.windowEnd)
        val friday = Errands.parse("print the notes by Friday", monday)!!
        assertEquals(java.time.DayOfWeek.FRIDAY, java.time.Instant.ofEpochMilli(friday.windowEnd!!).atZone(zone).dayOfWeek)
        val span = Errands.parse("call the bank between 2 and 4pm", monday)!!
        assertEquals(LocalTime.of(14, 0), java.time.Instant.ofEpochMilli(span.windowStart!!).atZone(zone).toLocalTime())
        assertEquals(LocalTime.of(16, 0), java.time.Instant.ofEpochMilli(span.windowEnd!!).atZone(zone).toLocalTime())
        // A place and a window together.
        val both = Errands.parse("in town: buy a charger this weekend", monday)!!
        assertEquals("TOWN", both.place)
        assertEquals(java.time.DayOfWeek.SATURDAY, java.time.Instant.ofEpochMilli(both.windowStart!!).atZone(zone).dayOfWeek)
    }

    private fun errand(place: String? = null, start: Long? = null, end: Long? = null, nudged: Long? = null) =
        ErrandRow("e1", "Buy bread", place, start, end, 0, null, nudged)

    @Test
    fun `it speaks where he is, once, and as its window closes`() {
        val now = monday.toInstant().toEpochMilli()
        assertEquals(1, Errands.due(listOf(errand(place = "TOWN")), "TOWN", now).size)
        assertTrue("not at home", Errands.due(listOf(errand(place = "TOWN")), "HOME", now).isEmpty())
        assertTrue("said an hour ago", Errands.due(listOf(errand(place = "TOWN", nudged = now - 60 * 60_000L)), "TOWN", now).isEmpty())
        // A campus errand, anywhere on campus; a library one only in the library.
        assertEquals(1, Errands.due(listOf(errand(place = "CAMPUS")), "LIBRARY", now).size)
        assertTrue(Errands.due(listOf(errand(place = "LIBRARY")), "CAMPUS", now).isEmpty())
        // Closing within three hours: said once.
        val closing = errand(end = now + 2 * 60 * 60_000L)
        assertTrue(Errands.due(listOf(closing), null, now).single().second.startsWith("its window closes at"))
        assertTrue(Errands.due(listOf(closing.copy(nudgedAt = now - 60_000L)), null, now).isEmpty())
        // Not open yet: nothing.
        assertTrue(Errands.due(listOf(errand(place = "TOWN", start = now + 60 * 60_000L)), "TOWN", now).isEmpty())
    }

    @Test
    fun `a place shared from Google Maps is read, pin first`() {
        val shared = "St. Andrew's Church\nChuka\nhttps://www.google.com/maps/place/St.+Andrew's+Church/@-0.3310,37.6470,17z/data=!3d-0.33184!4d37.64691"
        val f = MapLinks.parse(shared)!!
        assertEquals(-0.33184, f.lat, 1e-9)
        assertEquals(37.64691, f.lon, 1e-9)
        assertEquals("St. Andrew's Church", f.name)
        assertEquals("ST_ANDREW_S_CHURCH", MapLinks.category(f.name!!))
        assertEquals(-1.2921, MapLinks.parse("https://maps.google.com/?q=-1.2921,36.8219")!!.lat, 1e-9)
        assertEquals(36.8219, MapLinks.parse("geo:-1.2921,36.8219")!!.lon, 1e-9)
        // A short link has to be followed first; the text alone holds no position.
        val short = "Chuka University\nhttps://maps.app.goo.gl/AbC123xyz"
        assertNull(MapLinks.parse(short))
        assertEquals("https://maps.app.goo.gl/AbC123xyz", MapLinks.shortLink(short))
        assertEquals("Chuka University", MapLinks.name(short))
    }
}
