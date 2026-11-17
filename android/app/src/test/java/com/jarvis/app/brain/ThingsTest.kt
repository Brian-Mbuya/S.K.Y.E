package com.jarvis.app.brain

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one ledger in the shadow (2026-11-17, step 1): the six old places become one row each, and disagreements are listed. */
class ThingsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 11, 17)
    private fun at(h: Int, m: Int = 0, d: LocalDate = day) = d.atTime(h, m).atZone(zone)
    private val now = at(8)

    private fun kinds(l: Things.Ledger) = l.findings.map { it.kind }

    @Test
    fun aTitleIsReadDownToItsSubject() {
        assertEquals("COSC 464", Things.unitOf("cosc464 cat tomorrow"))
        assertNull(Things.unitOf("Buy airtime"))
        assertEquals(Things.subject("COSC 464 — CAT 1 at 10:00"), Things.subject("cosc464 cat"))
        assertEquals("gym", Things.subject("Gym at 17:30"))
    }

    @Test
    fun aReminderNamingAClassIsThatClasssAlarm() {
        val rows =
            listOf(
                Thing("class:COSC 464:$day", Thing.Type.CLASS, "COSC 464", unit = "COSC 464", start = at(10), end = at(12), source = Thing.Source.MESSAGE, from = setOf("classes")),
                Thing("reminder:r1", Thing.Type.REMINDER, "COSC 464 class", unit = "COSC 464", start = at(9, 30), source = Thing.Source.YOU, from = setOf("reminders")),
            )
        val l = Things.ledger(rows, now)
        assertEquals(1, l.things.size)
        assertEquals(listOf(at(9, 30)), l.things.single().alarms)
        assertTrue(l.findings.isEmpty())
    }

    @Test
    fun aCatWithTwoSetsOfRemindersIsFound() {
        val rows =
            listOf(
                Thing("coursework:COSC 464:CAT 1", Thing.Type.CAT, "COSC 464 — CAT 1", unit = "COSC 464", start = at(10), source = Thing.Source.MESSAGE, from = setOf("coursework")),
                Thing("reminder:r1", Thing.Type.REMINDER, "COSC 464 CAT 1", unit = "COSC 464", start = at(9), source = Thing.Source.SKYE, from = setOf("reminders")),
                Thing("reminder:r2", Thing.Type.REMINDER, "COSC 464 CAT", unit = "COSC 464", start = at(9, 5), source = Thing.Source.SKYE, from = setOf("reminders")),
            )
        val l = Things.ledger(rows, now)
        assertEquals(1, l.things.size)
        assertEquals(listOf(Things.Kind.TWO_ALARMS), kinds(l))
    }

    @Test
    fun aRingTheEveningBeforeAndOneOnTheDayAreNotADouble() {
        val rows =
            listOf(
                Thing("reminder:r1", Thing.Type.REMINDER, "Pay rent", start = at(20, d = day.minusDays(1)), source = Thing.Source.YOU, from = setOf("reminders")),
                Thing("reminder:r2", Thing.Type.REMINDER, "Pay rent", start = at(9), source = Thing.Source.YOU, from = setOf("reminders")),
            )
        val l = Things.ledger(rows, now)
        assertEquals(2, l.things.size)
        assertTrue(l.findings.isEmpty())
    }

    @Test
    fun oneReminderSetTwiceIsADoubleRingAndATimelessTaskTakesItsRemindersTime() {
        val twice =
            listOf(
                Thing("reminder:r1", Thing.Type.REMINDER, "Call the landlord", start = at(15), source = Thing.Source.YOU, from = setOf("reminders")),
                Thing("reminder:r2", Thing.Type.REMINDER, "Call the landlord", start = at(15, 2), source = Thing.Source.YOU, from = setOf("reminders")),
            )
        val a = Things.ledger(twice, now)
        assertEquals(1, a.things.size)
        assertEquals(listOf(Things.Kind.TWO_ALARMS), kinds(a))
        val b = Things.ledger(listOf(twice[0], Thing("task:t1", Thing.Type.TASK, "Call the landlord", source = Thing.Source.YOU, from = setOf("tasks"))), now)
        assertEquals(1, b.things.size)
        assertEquals(at(15), b.things.single().start)
        assertEquals(listOf(Things.Kind.TWICE), kinds(b))
        assertNull(Things.unitOf("Room 204 at 10:00"))
    }

    @Test
    fun oneMeetingInTheChatAndTheCalendarIsOneThingAndHisCalendarsTitleStaysOut() {
        val rows =
            listOf(
                Thing("calendar:7:$day", Thing.Type.MEETING, "Rotaract weekly fellowship", start = at(19), end = at(21), source = Thing.Source.CALENDAR, from = setOf("calendar"), private = true),
                Thing("class:Rotaract Weekly Fellowship:$day", Thing.Type.MEETING, "Rotaract Weekly Fellowship", start = at(19, 15), place = "TOWN", source = Thing.Source.MESSAGE, from = setOf("classes")),
            )
        val l = Things.ledger(rows, now)
        assertEquals(1, l.things.size)
        // The message is the stronger word, so its row stands and takes what the calendar knew.
        val t = l.things.single()
        assertEquals("TOWN", t.place)
        assertEquals(at(21), t.end)
        assertEquals(setOf("calendar", "classes"), t.from)
        assertEquals(listOf(Things.Kind.TWICE), kinds(l))
        val private = Things.ledger(rows.map { it.copy(source = Thing.Source.CALENDAR, private = true) }, now)
        assertTrue(private.findings.single().line.startsWith("a calendar event"))
    }

    @Test
    fun aDatedCatAndItsTaskDueThatDayAreOneThing() {
        val rows =
            listOf(
                Thing("coursework:COSC 428:CAT", Thing.Type.CAT, "COSC 428 — CAT", unit = "COSC 428", due = at(23, 59), source = Thing.Source.MESSAGE, from = setOf("coursework"), noDone = true),
                Thing("task:t9", Thing.Type.TASK, "COSC 428 CAT", unit = "COSC 428", start = at(14), source = Thing.Source.YOU, from = setOf("tasks")),
            )
        val l = Things.ledger(rows, now)
        assertEquals(1, l.things.size)
        // The task can tick it, so the merged thing can be done.
        assertEquals(listOf(Things.Kind.TWICE), kinds(l))
    }

    @Test
    fun theGymAtTwoTimesIsFoundAndTwoDifferentUnitsNeverMerge() {
        val rows =
            listOf(
                Thing("routine:gym:$day", Thing.Type.ROUTINE, "Gym", start = at(17), end = at(18), from = setOf("routine")),
                Thing("routine:pick:gym:$day", Thing.Type.ROUTINE, "Gym", start = at(6), end = at(7), from = setOf("routine")),
                Thing("class:COSC 464:$day", Thing.Type.CLASS, "COSC 464", unit = "COSC 464", start = at(10), from = setOf("classes")),
                Thing("class:COSC 428:$day", Thing.Type.CLASS, "COSC 428", unit = "COSC 428", start = at(10), from = setOf("classes")),
            )
        val l = Things.ledger(rows, now)
        assertEquals(4, l.things.size)
        assertEquals(listOf(Things.Kind.TWO_TIMES), kinds(l))
        assertEquals("Gym is at two times: 06:00 and 17:00.", l.findings.single().line)
    }

    @Test
    fun anAssessmentNothingCanTickAndAChatMeetingNeverClosedAreFound() {
        val rows =
            listOf(
                Thing("coursework:COSC 472:assignment", Thing.Type.DEADLINE, "COSC 472 — assignment", unit = "COSC 472", due = at(17, d = day.plusDays(3)), from = setOf("coursework"), noDone = true),
                Thing("class:DevFest:${day.minusDays(2)}", Thing.Type.MEETING, "DevFest", start = at(9, d = day.minusDays(2)), status = "UNCONFIRMED", source = Thing.Source.MESSAGE, from = setOf("classes")),
                Thing("class:Game:${day.minusDays(2)}", Thing.Type.MEETING, "Game", start = at(9, d = day.minusDays(2)), status = "CANCELLED", source = Thing.Source.MESSAGE, from = setOf("classes")),
            )
        val l = Things.ledger(rows, now)
        assertEquals(setOf(Things.Kind.NO_DONE, Things.Kind.STALE), kinds(l).toSet())
        assertEquals(2, l.findings.size)
    }

    @Test
    fun theSameFindingsGiveTheSameSignatureWhateverTheOrder() {
        val rows =
            listOf(
                Thing("routine:gym:$day", Thing.Type.ROUTINE, "Gym", start = at(17), from = setOf("routine")),
                Thing("routine:pick:gym:$day", Thing.Type.ROUTINE, "Gym", start = at(6), from = setOf("routine")),
                Thing("coursework:COSC 472:assignment", Thing.Type.DEADLINE, "COSC 472 — assignment", unit = "COSC 472", from = setOf("coursework"), noDone = true),
            )
        assertEquals(Things.ledger(rows, now).signature, Things.ledger(rows.reversed(), now).signature)
        assertEquals("", Things.ledger(rows.take(1), now).signature)
    }
}
