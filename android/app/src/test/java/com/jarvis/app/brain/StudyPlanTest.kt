package com.jarvis.app.brain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * His December plan (2026-10-13): six units to revise and a project, "one or two sessions per day not more than
 * that", spaced and interleaved, around the rest of his day.
 */
class StudyPlanTest {
    private val units = listOf("COSC 428", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 482")

    @Test
    fun `one sitting in the run-up, two in the last three weeks, none out of season`() {
        assertEquals(1, StudyPlan.sessionsOn(LocalDate.of(2026, 10, 13)))
        assertEquals(2, StudyPlan.sessionsOn(LocalDate.of(2026, 11, 20)))
        assertEquals(0, StudyPlan.sessionsOn(LocalDate.of(2026, 9, 1)))
        assertEquals(0, StudyPlan.sessionsOn(LocalDate.of(2027, 1, 5)))
    }

    @Test
    fun `the project is not revised, and two sittings are two units`() {
        val day = LocalDate.of(2026, 11, 20)
        val picks = StudyPlan.pick(units, emptyList(), day)
        assertEquals(2, picks.size)
        assertEquals(2, picks.distinct().size)
        assertFalse(picks.contains("COSC 482"))
    }

    @Test
    fun `the unit longest untouched comes first, and a worry counts more`() {
        val day = LocalDate.of(2026, 10, 20)
        val history =
            listOf("COSC 428", "COSC 434", "COSC 435", "COSC 451", "COSC 464").mapIndexed { i, u -> StudyPlan.Session(u, day.minusDays((i + 1).toLong()).toString()) } +
                StudyPlan.Session("COSC 472", day.minusDays(9).toString())
        assertEquals(listOf("COSC 472"), StudyPlan.pick(units, history, day))
        // Named a worry, a unit two days old outranks... not one nine days old, but beats its peers.
        val worried = StudyPlan.pick(units, history.filterNot { it.unit == "COSC 472" } + StudyPlan.Session("COSC 472", day.minusDays(1).toString()), day, StudyPlan.Settings(worries = setOf("COSC 428")))
        assertEquals(listOf("COSC 464"), worried)
        // Done today: not again today.
        assertTrue(StudyPlan.pick(units, listOf(StudyPlan.Session("COSC 472", day.toString())), day).none { it == "COSC 472" })
    }

    @Test
    fun `a near exam pulls its unit forward`() {
        val day = LocalDate.of(2026, 11, 25)
        val history = units.map { StudyPlan.Session(it, day.minusDays(3).toString()) }
        val picks = StudyPlan.pick(units, history, day, exams = mapOf("COSC 451" to day.plusDays(2)))
        assertEquals("COSC 451", picks.first())
        assertTrue(StudyPlan.focus("COSC 451", history, day).startsWith("COSC 451 · 3 days since you last revised it"))
    }
}
