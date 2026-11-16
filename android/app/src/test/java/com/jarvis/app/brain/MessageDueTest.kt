package com.jarvis.app.brain

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A task made from a chat carries the due its line names, in exact code (2026-11-16). Lines are made up in his chats' shape. */
class MessageDueTest {
    private val z = ZoneId.of("Africa/Nairobi")
    private val monday5pm = ZonedDateTime.of(2026, 11, 16, 17, 0, 0, 0, z)
    private val units = setOf("COSC 434", "COSC 451")

    private fun due(line: String) = MessageDue.of(line, monday5pm, units)?.toLocalDateTime()

    @Test
    fun `a day and a clock is that moment`() {
        assertEquals(LocalDateTime.of(2026, 11, 20, 17, 0), due("Everyone must submit the 434 assignment by Friday 5pm"))
        assertEquals(LocalDateTime.of(2026, 11, 17, 9, 0), due("Send it by 9am"))
    }

    @Test
    fun `a day alone is the start of it when it is by or before that day, else the evening`() {
        assertEquals(LocalDateTime.of(2026, 11, 17, 8, 0), due("Brian send me the report by tomorrow"))
        assertEquals(LocalDateTime.of(2026, 11, 17, 18, 0), due("Brian bring the HDMI cable for the presentation kesho"))
    }

    @Test
    fun `before Monday said on a Monday is next Monday`() {
        assertEquals(LocalDateTime.of(2026, 11, 23, 8, 0), due("Brian please print the group report before Monday"))
    }

    @Test
    fun `a part of the day and a bare school hour`() {
        assertEquals(LocalDateTime.of(2026, 11, 16, 21, 0), due("Each member should send their part by tonight"))
        assertEquals(LocalDateTime.of(2026, 11, 16, 19, 0), due("Brian tuma hiyo document jioni"))
        // 17:00 has just passed when it is said at 17:00: tomorrow's.
        assertEquals(LocalDateTime.of(2026, 11, 17, 17, 0), due("Please send me the notes before 5"))
    }

    @Test
    fun `no day or time said is no due`() {
        assertNull(due("Brian please add the references section then send it back"))
    }
}
