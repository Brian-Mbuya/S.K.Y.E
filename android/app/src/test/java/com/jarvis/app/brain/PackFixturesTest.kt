package com.jarvis.app.brain

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two posts in Brian's screenshot (2026-10-19 pack, brief 01 D), written again in their shape: a fashion pop-up
 * for 17 Oct at Pambo City, and a prison visit with KSh 350 transport. Each is a candidate event, asked as "Add …?",
 * never put on his day by itself, and its cost is said when the post gives one.
 */
class PackFixturesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val wed = ZonedDateTime.of(2026, 10, 14, 18, 20, 0, 0, zone)
    private val units = setOf("COSC 428", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 482")

    private val popUp =
        "📢 CHUKA FITS POP-UP 🔥\nFashion pop-up x Trap & R&B night\n🗓️ Saturday 17th October\n📍 Pambo City\n⏰ 2pm till late\nEntry KSh 200. Pull up in your best fit!"
    private val visit = "Prison Visit 🙏 this Saturday 17th. Transport is KSh 350, pay to Mary by Thursday. We leave the main gate at 7am."

    @Test
    fun `the pop-up is a candidate event on the 17th at Pambo City`() {
        val line = MessageReader.line("Chuka Fits 🛍️: Kev", popUp, wed.toInstant().toEpochMilli())
        val r = MessageReader.event(line, units, wed)
        assertNotNull("the pop-up was not read as an event", r)
        assertEquals(MessageReader.Kind.EVENT, r!!.kind)
        val e = r.event!!
        assertEquals(LocalDate.of(2026, 10, 17), e.date)
        assertEquals("14:00", e.time.toString())
        assertTrue("venue was ${e.venue}", e.venue?.contains("Pambo", ignoreCase = true) == true)
        // A question, never a booking.
        assertTrue(e.headline, e.headline.startsWith("Add "))
        assertTrue("cost missing from: ${r.summary}", r.summary.contains("KSh 200"))
    }

    @Test
    fun `the prison visit is a candidate event, its transport said`() {
        val line = MessageReader.line("Christian Union: Mary", visit, wed.toInstant().toEpochMilli())
        val r = MessageReader.event(line, units, wed)
        assertNotNull("the visit was not read as an event", r)
        val e = r!!.event!!
        assertEquals(LocalDate.of(2026, 10, 17), e.date)
        assertEquals("07:00", e.time.toString())
        assertTrue(e.headline, e.headline.startsWith("Add "))
        assertTrue("cost missing from: ${r.summary}", r.summary.contains("KSh 350"))
    }
}
