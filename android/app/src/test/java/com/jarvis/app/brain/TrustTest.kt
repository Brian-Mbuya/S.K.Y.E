package com.jarvis.app.brain

import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-08: a class change from someone who has always been right is applied, with an undo. */
class TrustTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val monday = LocalDate.of(2026, 10, 12)

    private fun row(id: Long, who: String, status: String, kind: ScheduleChange.Kind = ScheduleChange.Kind.MOVED) =
        ScheduleChangeRow(id = id, unit = "COSC 451", kind = kind.name, date = monday.toString(), time = "07:00", venue = null, source = "EB1/CS/23 · $who", excerpt = "Cosc 451 tomorrow 7am", confidence = 0.8, status = status, createdAt = 0, decidedAt = 0)

    private val change = ScheduleChange(ScheduleChange.Kind.EXTRA, "COSC 451", monday, LocalTime.of(7, 0), null, "EB1/CS/23 · Silvia", "Cosc 451 tomorrow 7am", 0.8)

    @Test
    fun `three words taken and none refused is trust, one undo is not`() {
        // Outside the class group (a unit's own chat): trust is earned.
        val elsewhere = change.copy(source = "COSC 451 GROUP · Silvia")
        val taken = (1L..3L).map { row(it, "Silvia", ScheduleChangeRow.ACCEPTED) }
        assertTrue(Trust.applies(elsewhere, Consequence.Outcome.NEW, taken))
        assertFalse("two is not enough", Trust.applies(elsewhere, Consequence.Outcome.NEW, taken.take(2)))
        assertFalse("an undo costs it", Trust.applies(elsewhere, Consequence.Outcome.NEW, taken + row(4, "Silvia", ScheduleChangeRow.IGNORED)))
        assertFalse("someone else's record is not hers", Trust.applies(elsewhere.copy(source = "COSC 451 GROUP · Kevin"), Consequence.Outcome.NEW, taken))
        // The class group decides his classes now (2026-11-03): applied at once, until he undoes one of that person's.
        assertTrue(Trust.applies(change, Consequence.Outcome.NEW, emptyList()))
        assertFalse(Trust.applies(change, Consequence.Outcome.NEW, listOf(row(4, "Silvia", ScheduleChangeRow.IGNORED))))
        // Events stay his to choose; a guess (unit not named) and a repeat are never applied.
        assertFalse(Trust.applies(change.copy(kind = ScheduleChange.Kind.EVENT), Consequence.Outcome.NEW, taken))
        assertFalse(Trust.applies(change.copy(confidence = 0.6), Consequence.Outcome.NEW, taken))
        assertFalse(Trust.applies(change, Consequence.Outcome.DUPLICATE, taken))
    }

    @Test
    fun `the applied card says who and offers undo, and is gone once its day is past`() {
        val now = monday.minusDays(1).atTime(20, 0).atZone(zone)
        val card = InterventionEngine.forApplied(row(9, "Silvia", ScheduleChangeRow.ACCEPTED), now, 4 to 0)
        assertNotNull(card)
        assertTrue(card!!.title, card.title.startsWith("Applied: "))
        // In the class group the group's word is the reason (2026-11-03); elsewhere, the person's record.
        assertTrue(card.body, card.body.contains("the class group said it"))
        val elsewhere = InterventionEngine.forApplied(row(9, "Silvia", ScheduleChangeRow.ACCEPTED).copy(source = "COSC 451 GROUP · Silvia"), now, 4 to 0)!!
        assertTrue(elsewhere.body, elsewhere.body.contains("Silvia has been right 4 times"))
        assertEquals(listOf(InterventionAction.UNDO, InterventionAction.KEEP), card.actions)
        assertNull(InterventionEngine.forApplied(row(9, "Silvia", ScheduleChangeRow.ACCEPTED), monday.plusDays(1).atTime(9, 0).atZone(zone), 4 to 0))
    }
}
