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
    // What he told Skye on 10-13: 482 is the project.
    private val his = StudyPlan.Settings(project = setOf("COSC 482"))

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
        val picks = StudyPlan.pick(units, emptyList(), day, StudyPlan.Settings(project = setOf("COSC 482")))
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
        assertEquals(listOf("COSC 472"), StudyPlan.pick(units, history, day, his))
        // Named a worry, a unit two days old outranks... not one nine days old, but beats its peers.
        val worried = StudyPlan.pick(units, history.filterNot { it.unit == "COSC 472" } + StudyPlan.Session("COSC 472", day.minusDays(1).toString()), day, his.copy(worries = setOf("COSC 428")))
        assertEquals(listOf("COSC 464"), worried)
        // Done today: not again today.
        assertTrue(StudyPlan.pick(units, listOf(StudyPlan.Session("COSC 472", day.toString())), day, his).none { it == "COSC 472" })
    }

    @Test
    fun `sittings bend to the day - his sleep, how he is, his free time`() {
        val runUp = LocalDate.of(2026, 10, 20)
        val s = StudyPlan.Settings()
        assertEquals(1 to 90, StudyPlan.today(runUp, StudyPlan.Condition(lastNightMinutes = 420, usualNightMinutes = 420, freeMinutes = 240), s))
        // A free day and a good night: two, and longer ("when I have time").
        assertEquals(2 to 120, StudyPlan.today(runUp, StudyPlan.Condition(lastNightMinutes = 420, usualNightMinutes = 420, freeMinutes = 7 * 60), s))
        // A short night: one, an hour.
        assertEquals(1 to 60, StudyPlan.today(LocalDate.of(2026, 11, 25), StudyPlan.Condition(lastNightMinutes = 250, usualNightMinutes = 414, freeMinutes = 7 * 60), s))
        // Unwell, or no room in the day: none.
        assertEquals(0, StudyPlan.today(runUp, StudyPlan.Condition(homeWhy = HomeWhy.Reason.UNWELL), s).first)
        assertEquals(0, StudyPlan.today(runUp, StudyPlan.Condition(freeMinutes = 60), s).first)
        // His own sitting length, when he said one.
        assertEquals(1 to 60, StudyPlan.today(runUp, StudyPlan.Condition(freeMinutes = 240), StudyPlan.Settings(sessionMinutes = 60)))
    }

    @Test
    fun `a CAT pulls its unit forward harder than the finals`() {
        val day = LocalDate.of(2026, 11, 5)
        val history = units.map { StudyPlan.Session(it, day.minusDays(4).toString()) }
        assertEquals("COSC 464", StudyPlan.pick(units, history, day, his, exams = mapOf("COSC 464" to day.plusDays(6)), count = 1).single())
    }

    @Test
    fun `what he tells Skye becomes the plan`() {
        val a = mapOf(
            Questions.PROJECT to Questions.Answer(listOf("COSC 482"), 0),
            Questions.WORRIES to Questions.Answer(listOf("COSC 464", "COSC 428"), 0),
            Questions.SESSION to Questions.Answer(listOf(Questions.DEPENDS), 0),
            Questions.EXAMS to Questions.Answer(listOf("9 Dec"), 0),
            Questions.GAMING to Questions.Answer(listOf("Evenings"), 0),
        )
        val s = Questions.studySettings(a)
        assertEquals(setOf("COSC 482"), s.project)
        assertEquals(setOf("COSC 464", "COSC 428"), s.worries)
        assertEquals(null, s.sessionMinutes)
        assertEquals(LocalDate.of(2026, 12, 9), Questions.examsStart(a, 2026))
        assertTrue(19 in Questions.gamingHours(a))
        // Asked only what is not answered yet; the bank for a friend's empty phone asks all of it.
        assertTrue(Questions.bank(units, LocalDate.of(2026, 10, 13), a.keys).isEmpty())
        assertEquals(5, Questions.bank(units, LocalDate.of(2026, 10, 13), emptySet()).size)
    }

    @Test
    fun `a near exam pulls its unit forward`() {
        val day = LocalDate.of(2026, 11, 25)
        val history = units.map { StudyPlan.Session(it, day.minusDays(3).toString()) }
        val picks = StudyPlan.pick(units, history, day, his, exams = mapOf("COSC 451" to day.plusDays(2)))
        assertEquals("COSC 451", picks.first())
        assertTrue(StudyPlan.focus("COSC 451", history, day).startsWith("COSC 451 · 3 days since you last revised it"))
    }
}
