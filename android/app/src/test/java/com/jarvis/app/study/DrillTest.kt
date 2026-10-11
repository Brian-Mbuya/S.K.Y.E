package com.jarvis.app.study

import com.jarvis.app.data.remote.DrillAsked
import com.jarvis.app.data.remote.DrillGraded
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-11, Brian: "currently I need him mainly for school work". */
class DrillTest {
    @Test
    fun `how he asks for a quiz`() {
        assertEquals("434", Drill.startOf("quiz me on 434"))
        assertEquals("434", Drill.startOf("Quiz me on COSC 434"))
        assertEquals("434", Drill.startOf("test me in cosc434"))
        assertEquals("", Drill.startOf("quiz me"))
        assertEquals("", Drill.startOf("Jarvis, drill me!"))
        assertEquals("451", Drill.startOf("past papers for 451"))
        assertEquals("networks", Drill.startOf("quiz me on networks"))
        assertNull(Drill.startOf("remind me to revise 434 at 6pm"))
        assertNull(Drill.startOf("open whatsapp"))
    }

    @Test
    fun `stop and skip, and nothing else`() {
        assertTrue(Drill.isStop("stop") && Drill.isStop("End the quiz") && Drill.isStop("enough."))
        assertTrue(Drill.isSkip("skip") && Drill.isSkip("next question"))
        assertFalse(Drill.isStop("stop and wait protocol"))
        assertFalse(Drill.isSkip("next generation firewalls"))
    }

    @Test
    fun `with no unit named, the nearest CAT or exam ahead is drilled`() {
        val today = LocalDate.of(2026, 10, 11)
        val ahead = listOf("COSC 451" to LocalDate.of(2026, 11, 20), "COSC 434" to LocalDate.of(2026, 11, 3), "COSC 472" to LocalDate.of(2026, 10, 1))
        assertEquals("COSC 434", Drill.nearestUnit(ahead, today))
        assertNull(Drill.nearestUnit(emptyList(), today))
    }

    @Test
    fun `the card shows the question, then the marking`() {
        val q = DrillAsked("q1", "List any four goals for component-oriented programming.", 4, "COSC 434", "not tried yet")
        assertEquals("Q1 · COSC 434 · 4 marks · not tried yet\n\nList any four goals for component-oriented programming.\n\nType your answer, “skip”, or “stop”.", Drill.show(q, 1))
        val g = DrillGraded(score = 2, marks = 4, got = listOf("reusability", "maintainability"), missed = listOf("modularity"), modelAnswer = "Reusability, maintainability, modularity, portability.", say = "Two of four, sir.", grounded = true)
        assertEquals(
            "2/4 — Two of four, sir.\n✓ reusability; maintainability\n✗ modularity\n\nFull marks: Reusability, maintainability, modularity, portability.",
            Drill.marked(g),
        )
        assertEquals(
            "Quiz ended — 5/9 over 2 questions. The ones you missed come back first next time.",
            Drill.summary(Drill.Sitting("434", q, listOf("q1", "q2"), 5, 9, 2)),
        )
    }
}
