package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedAssessment
import com.jarvis.app.data.local.CachedTask
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** His two CATs of 29 Sep, open with no due date, must be somewhere he looks. */
class CourseworkTest {
    private val today = LocalDate.of(2026, 9, 29)
    private val now = today.atTime(10, 30)

    private val cat435 =
        CachedTask(
            "t435", "COSC 435 — CAT 1 (individual)",
            "Choose a system interface (an ERP, a system, a website…), find its issues and what to adjust, show how to improve them, and build a prototype of the improved design. 30 marks. Due date not given yet.",
            "pending", 0,
        )
    private val cat434 =
        CachedTask(
            "t434", "COSC 434 — CAT (group project)",
            "With your previous group: find a real-world problem and solve it using your group's architecture; notes not more than 5 pages. Groups present each week from next week.",
            "pending", 0,
        )
    private val errand = CachedTask("t1", "get cosc 428 papers", null, "pending", 0)

    @Test
    fun `coursework is a unit, a dash, and the work — an errand is not`() {
        assertTrue(CourseworkBook.isCoursework(cat435.title))
        assertTrue(CourseworkBook.isCoursework(cat434.title))
        assertTrue(CourseworkBook.isCoursework("COSC 434 — group work"))
        assertTrue(CourseworkBook.isCoursework("COSC 434 — assignment · ≤5 pages"))
        assertFalse(CourseworkBook.isCoursework(errand.title))
        assertFalse(CourseworkBook.isCoursework("COSC 435 — class moved to 2pm"))
    }

    @Test
    fun `both CATs are open with no due date, the one worth marks first`() {
        val open = CourseworkBook.open(listOf(errand, cat434, cat435), emptyList(), today)
        assertEquals(listOf("COSC 435 — CAT 1 (individual)", "COSC 434 — CAT (group project)"), open.map { it.title })
        assertEquals(30, open[0].marks)
        assertTrue(open[1].group)
        assertEquals("30 marks · no due date yet", CourseworkBook.meta(open[0], now))
        assertEquals("group · no due date yet", CourseworkBook.meta(open[1], now))
        assertEquals("2 CATS OPEN · COSC 435 · COSC 434", CourseworkBook.homeLine(open, now))
    }

    @Test
    fun `a done task is not open`() {
        assertTrue(CourseworkBook.open(listOf(cat435.copy(status = "done")), emptyList(), today).isEmpty())
    }

    @Test
    fun `a dated assessment for the same CAT gives it its due date, once`() {
        val dated = CachedAssessment("a1", "COSC 435", "CAT", "COSC 435 — CAT 1", "2026-10-02", "17:00", null)
        val open = CourseworkBook.open(listOf(cat435, cat434), listOf(dated), today)
        val c = open.first()
        assertEquals("COSC 435 — CAT 1 (individual)", c.title)
        assertEquals(LocalDateTime.of(2026, 10, 2, 17, 0), c.due)
        assertEquals("a1", c.assessmentId)
        assertEquals("30 marks · due Fri 17:00 · in 3 days", CourseworkBook.meta(c, now))
        // The same assessment is not shown twice, and it does not date the other unit's work.
        assertEquals(2, open.size)
        assertNull(open[1].due)
        assertEquals("2 CATS OPEN · COSC 435 due Fri 17:00 · in 3 days", CourseworkBook.homeLine(open, now))
    }

    @Test
    fun `CAT 2 does not take CAT 1's date`() {
        val cat2 = CachedAssessment("a2", "COSC 435", "CAT", "COSC 435 CAT 2", "2026-11-10", null, null)
        val open = CourseworkBook.open(listOf(cat435), listOf(cat2), today)
        assertNull(open.first { it.taskId == "t435" }.due)
        // …and CAT 2 still shows, on its own.
        assertTrue(open.any { it.assessmentId == "a2" && it.taskId == null })
    }

    @Test
    fun `revision aims at the coursework when no dated assessment is near`() {
        val open = CourseworkBook.open(listOf(cat435, cat434), emptyList(), today)
        assertEquals("COSC 435 CAT 1 (individual) (no due date yet)", CourseworkBook.focus(open, now))
    }

    @Test
    fun `the class of that unit is the moment to ask for the due date`() {
        val open = CourseworkBook.open(listOf(cat435, cat434), emptyList(), today)
        assertEquals("CAT 1 (individual) is open with no due date — ask in class.", CourseworkBook.classNote(open, "COSC 435", now))
        assertNull(CourseworkBook.classNote(open, "COSC 451", now))
    }

    @Test
    fun `the morning brief names what is open`() {
        val open = CourseworkBook.open(listOf(cat435, cat434), emptyList(), today)
        assertEquals("2 CATs open: COSC 435 (no due date yet), COSC 434 (no due date yet)", CourseworkBook.briefLine(open, now))
        assertNull(CourseworkBook.briefLine(emptyList(), now))
    }

    @Test
    fun `a due date rings the evening before and on the day`() {
        val due = LocalDateTime.of(2026, 10, 2, 17, 0)
        assertEquals(listOf(LocalDateTime.of(2026, 10, 1, 19, 0), LocalDateTime.of(2026, 10, 2, 15, 0)), CourseworkBook.reminderMoments(due, now))
        // An untimed due date rings at 08:00 on the day; moments already gone are dropped.
        val untimed = LocalDateTime.of(2026, 9, 30, 23, 59)
        assertEquals(listOf(LocalDateTime.of(2026, 9, 30, 8, 0)), CourseworkBook.reminderMoments(untimed, LocalDateTime.of(2026, 9, 29, 20, 0)))
    }
}
