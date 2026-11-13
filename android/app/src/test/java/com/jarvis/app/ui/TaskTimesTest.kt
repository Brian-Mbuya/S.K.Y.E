package com.jarvis.app.ui

import com.jarvis.app.data.local.CachedTask
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A task with a time is in the day, not only in its list. */
class TaskTimesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 11, 13, 16, 0, 0, 0, zone)

    private fun task(title: String, status: String = "pending") = CachedTask("id-$title", title, null, status, 0)

    @Test
    fun `a clock in the title is read, morning or evening`() {
        assertEquals(LocalTime.of(20, 0), TaskTimes.clock("Virtual Debate at 8pm"))
        assertEquals(LocalTime.of(7, 30), TaskTimes.clock("Call home 7.30 am"))
        assertEquals(LocalTime.of(14, 15), TaskTimes.clock("Meet at 14:15"))
        assertEquals(LocalTime.of(0, 0), TaskTimes.clock("Submit by 12am"))
        assertNull(TaskTimes.clock("Assist with the project"))
        assertNull(TaskTimes.clock("COSC 434 notes"))
    }

    @Test
    fun `tonight's online meeting is on today, at eight`() {
        val day = TaskTimes.commitments(listOf(task("Virtual Debate at 8pm"), task("Assist with the project")), emptyMap(), now) { false }
        assertEquals(listOf("Virtual Debate at 8pm"), day.map { it.title })
        assertEquals(now.withHour(20), day.single().start)
        assertEquals("task:id-Virtual Debate at 8pm", day.single().key)
    }

    @Test
    fun `a due time kept for the task wins over its words`() {
        val saturday = now.plusDays(1).withHour(14)
        val day = TaskTimes.commitments(listOf(task("GameDay at 9pm")), mapOf("GameDay at 9pm" to saturday.toInstant().toEpochMilli()), now) { false }
        assertEquals(saturday, day.single().start)
    }

    @Test
    fun `past, done, or coursework is not put in the day`() {
        assertTrue(TaskTimes.commitments(listOf(task("Stand-up at 9am")), emptyMap(), now) { false }.isEmpty())
        assertTrue(TaskTimes.commitments(listOf(task("Debate at 8pm", status = "done")), emptyMap(), now) { false }.isEmpty())
        assertTrue(TaskTimes.commitments(listOf(task("COSC 472 — CAT 1 at 8pm")), emptyMap(), now) { true }.isEmpty())
        val gone = now.minusHours(2).toInstant().toEpochMilli()
        assertTrue(TaskTimes.commitments(listOf(task("See Maria")), mapOf("See Maria" to gone), now) { false }.isEmpty())
    }
}
