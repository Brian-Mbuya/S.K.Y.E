package com.jarvis.app.brain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The December revision plan, simulated (roadmap M8's gate): three weeks before the finals, every day planned as Skye
 * would plan it and each sitting taken. Never more than two a day, two different units when two, every unit covered,
 * the heavier ones (464, 428) more often, and a CAT pulling its unit forward as it nears.
 */
class DecemberPlanTest {
    private val units = listOf("COSC 428", "COSC 434", "COSC 435", "COSC 451", "COSC 464", "COSC 472", "COSC 482")
    private val settings = StudyPlan.Settings(project = setOf("COSC 482"))

    private fun simulate(from: LocalDate, days: Long, exams: Map<String, LocalDate> = emptyMap()): List<StudyPlan.Session> {
        val history = mutableListOf<StudyPlan.Session>()
        for (d in 0 until days) {
            val day = from.plusDays(d)
            val picked = StudyPlan.pick(units, history, day, settings, exams)
            assertTrue("$day: ${picked.size} sittings", picked.size <= 2)
            assertEquals("$day: two sittings are two units", picked.size, picked.distinct().size)
            picked.forEach { history += StudyPlan.Session(it, day.toString()) }
        }
        return history
    }

    @Test
    fun `three weeks before the finals - at most two a day, every exam unit, the heavy ones more`() {
        val history = simulate(StudyPlan.FINALS.minusDays(21), 21)
        val revise = units - settings.project
        val counts = revise.associateWith { u -> history.count { it.unit == u } }
        assertTrue("every unit revised: $counts", counts.values.all { it >= 4 })
        assertTrue("no project revised as an exam", history.none { it.unit == "COSC 482" })
        val heavy = (counts.getValue("COSC 464") + counts.getValue("COSC 428")) / 2.0
        val rest = revise.filter { it !in StudyPlan.HEAVY }.map { counts.getValue(it) }.average()
        assertTrue("heavy $heavy vs the rest $rest", heavy >= rest)
        // Two a day in the last three weeks.
        assertEquals(42, history.size)
    }

    @Test
    fun `a CAT pulls its unit forward as it nears`() {
        val start = LocalDate.of(2026, 11, 2)
        val cat = mapOf("COSC 451" to start.plusDays(4))
        val history = simulate(start, 5, cat)
        assertTrue(history.count { it.unit == "COSC 451" } >= 2)
    }
}
