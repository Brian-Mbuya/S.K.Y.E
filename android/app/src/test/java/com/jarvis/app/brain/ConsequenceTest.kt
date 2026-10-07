package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.InterventionRow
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

/**
 * MESSAGE → CONSEQUENCE → SURFACE (pre-LLM hardening §1): a word is placed by what it
 * changes, how sure the reading is, and how long until he must act — never by how loud
 * it is written. The nine cases the milestone names, each against his real week.
 */
class ConsequenceTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    // Monday 21 September 2026: COSC 434 13:00–16:00 in SRP R403.
    private val monday = LocalDate.of(2026, 9, 21)
    private val slots =
        listOf(
            CachedSlot("m", "c1", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"),
            CachedSlot("t", "c2", "COSC 472", "IS", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi"),
            CachedSlot("w1", "c3", "COSC 435", "SE", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"),
        )

    private fun at(day: LocalDate, h: Int, m: Int = 0) = day.atTime(h, m).atZone(zone)

    private fun heard(text: String, title: String = "EB1/CS/23: Kelvin", today: LocalDate = monday) = ClassChanges.detect(title, text, slots, today)!!

    private fun row(
        id: Long,
        change: ScheduleChange,
        status: String = ScheduleChangeRow.PROPOSED,
        createdAt: Long = at(monday, 9).toInstant().toEpochMilli(),
    ) = ScheduleChangeRow(id, change.unit, change.kind.name, change.date.toString(), change.time?.toString(), change.venue, change.source, change.excerpt, change.confidence, status, createdAt, null)

    // --- 1 and 2: the same word, five minutes and two hours before --------------------------

    @Test
    fun `five minutes before class a room change interrupts, whatever it is written like`() {
        val venue = heard("COSC 434 will be in LT2 today")
        val r = Consequence.assess(venue, slots, emptyList(), at(monday, 12, 55))
        assertEquals(Consequence.Relevance.CHANGES_COMMITMENT, r.relevance)
        assertEquals(Consequence.Horizon.NOW, r.horizon)
        assertEquals(Urgency.URGENT, r.urgency)
        assertEquals(Consequence.Surface.INTERRUPT, r.surface)
        assertTrue(r.sure)
        // The consequence is the leave time, not the start: he had to be off by 12:30.
        assertEquals(at(monday, 12, 30), r.actBy)
    }

    @Test
    fun `two hours before class it still interrupts, and an unsure word is a notch quieter`() {
        val sure = Consequence.assess(heard("COSC 434 will be in LT2 today"), slots, emptyList(), at(monday, 11, 0))
        assertEquals(Consequence.Horizon.SOON, sure.horizon)
        assertEquals(Urgency.URGENT, sure.urgency)
        assertTrue(sure.why.any { it.startsWith("act within 90 min") })

        // "might": the same consequence, less sure. Still pushed, never said as fact.
        val hedged = Consequence.assess(heard("COSC 434 venue might be LT2 today"), slots, emptyList(), at(monday, 11, 0))
        assertEquals(Consequence.Horizon.SOON, hedged.horizon)
        assertFalse(hedged.sure)
        assertEquals(Urgency.HIGH, hedged.urgency)
        assertEquals(Consequence.Surface.INTERRUPT, hedged.surface)
        // At the last minute a doubt is still worth an interrupt: checking costs seconds.
        assertEquals(Urgency.URGENT, Consequence.assess(heard("COSC 434 venue might be LT2 today"), slots, emptyList(), at(monday, 12, 50)).urgency)

        // Six hours out, the word is loud enough to be pushed but not to cut through.
        assertEquals(Urgency.HIGH, Consequence.assess(heard("COSC 434 will be in LT2 today"), slots, emptyList(), at(monday, 7, 0)).urgency)
    }

    @Test
    fun `urgency comes from the consequence, not the capital letters`() {
        // Shouted, but about Wednesday: nothing to do today — a card, never a push.
        val shouted = heard("URGENT!!! COSC 435 venue changed to LT2 on Wednesday")
        val loud = Consequence.assess(shouted, slots, emptyList(), at(monday, 9))
        assertEquals(Consequence.Horizon.LATER, loud.horizon)
        assertEquals(Urgency.LOW, loud.urgency)
        // Said quietly, but his class is in ten minutes.
        val quiet = Consequence.assess(heard("434 is in lt2 today"), slots, emptyList(), at(monday, 12, 50))
        assertEquals(Urgency.URGENT, quiet.urgency)
    }

    // --- 3: contradictory messages ------------------------------------------------------------

    @Test
    fun `a correction replaces the card it corrects, and two people disagreeing leaves neither sure`() {
        val now = at(monday, 10)
        val first = heard("COSC 434 moved to 2pm today")
        val a = row(1, first)
        // The same person corrects himself: one card, sure, replacing the first.
        val fix = heard("Correction: COSC 434 now at 3pm today")
        val corrected = Consequence.intake(fix, slots, emptyList(), listOf(a), now)
        assertEquals(Consequence.Outcome.SUPERSEDES, corrected.outcome)
        assertEquals(listOf(1L), corrected.supersede)
        assertTrue(corrected.reading.sure)

        // Someone else says otherwise: the newer word leads, but it is contested.
        val b = row(2, fix, createdAt = at(monday, 9, 30).toInstant().toEpochMilli())
        val silvia = heard("COSC 434 moved to 2pm today", title = "EB1/CS/23: Silvia")
        val contested = Consequence.intake(silvia, slots, emptyList(), listOf(a.copy(status = ScheduleChangeRow.SUPERSEDED), b), now)
        assertEquals(Consequence.Outcome.SUPERSEDES, contested.outcome)
        assertFalse(contested.reading.sure)
        assertTrue(contested.reading.why.any { it == "contested: Kelvin said 15:00" })

        // On the card: unconfirmed, and who said what.
        val c = row(3, silvia, createdAt = at(monday, 9, 45).toInstant().toEpochMilli())
        val card = InterventionEngine.forChange(c, now, slots, siblings = listOf(a.copy(status = ScheduleChangeRow.SUPERSEDED), b.copy(status = ScheduleChangeRow.SUPERSEDED)))
        assertTrue(card.title, card.title.startsWith("Unconfirmed: "))
        assertTrue(card.body, card.body.startsWith("Kelvin said 15:00 — check the group."))

        // Against a change he already accepted: said as such, not quietly swapped.
        val off = heard("Guys COSC 434 no class today")
        val clash = Consequence.intake(off, slots, listOf(a.copy(status = ScheduleChangeRow.ACCEPTED)), listOf(a.copy(status = ScheduleChangeRow.ACCEPTED)), now)
        assertEquals(Consequence.Outcome.CONTRADICTS_ACCEPTED, clash.outcome)
    }

    @Test
    fun `someone confirming the class is on contests an earlier cancellation`() {
        val off = row(1, heard("Guys COSC 434 no class today"), createdAt = at(monday, 9).toInstant().toEpochMilli())
        val confirmed = at(monday, 10).toInstant().toEpochMilli() to "Silvia confirmed it at 10:00"
        val card = InterventionEngine.forChange(off, at(monday, 10, 5), slots, confirmed = confirmed)
        assertTrue(card.title.startsWith("Unconfirmed: "))
        assertTrue(card.body.startsWith("Silvia confirmed it at 10:00 — check the group."))
        // A confirmation from before the cancellation contests nothing.
        val stale = at(monday, 8).toInstant().toEpochMilli() to "Silvia confirmed it at 08:00"
        assertFalse(InterventionEngine.forChange(off, at(monday, 10, 5), slots, confirmed = stale).title.startsWith("Unconfirmed"))
    }

    // --- 4: a duplicate -------------------------------------------------------------------------

    @Test
    fun `the same news twice is one card and one push`() {
        val word = heard("COSC 434 will be in LT2 today")
        val first = row(1, word)
        // Forwarded to another group, or posted again: nothing new.
        val again = Consequence.intake(heard("COSC 434 will be in lt 2 today", title = "CS Year 4: Mary"), slots, emptyList(), listOf(first), at(monday, 11))
        assertEquals(Consequence.Outcome.DUPLICATE, again.outcome)
        assertEquals(Consequence.Surface.NONE, again.reading.surface)
        assertFalse(again.keep)
        // He ignored it: the same person saying it again does not ask again...
        val ignored = first.copy(status = ScheduleChangeRow.IGNORED)
        assertEquals(Consequence.Outcome.DUPLICATE, Consequence.intake(word, slots, emptyList(), listOf(ignored), at(monday, 11)).outcome)
        // ...and nor does anyone else, in any group (repair notes Z, 2026-10-07: his answer is about the event).
        assertEquals(Consequence.Outcome.DUPLICATE, Consequence.intake(heard("COSC 434 will be in LT2 today", title = "EB1/CS/23: Silvia"), slots, emptyList(), listOf(ignored), at(monday, 11)).outcome)
        assertEquals(Consequence.Outcome.DUPLICATE, Consequence.intake(heard("COSC 434 will be in LT2 today", title = "CS Year 4: Mary"), slots, emptyList(), listOf(ignored), at(monday, 11)).outcome)
    }

    // --- 5: an uncertain venue ------------------------------------------------------------------

    @Test
    fun `an uncertain room is said as unconfirmed, and a room not settled rides on the class card`() {
        val maybe = heard("COSC 434 venue might be LT2 today")
        assertEquals(ScheduleChange.Kind.VENUE, maybe.kind)
        assertEquals("might", Consequence.hedge(maybe.excerpt))
        val card = InterventionEngine.forChange(row(1, maybe), at(monday, 11), slots)
        assertEquals("Unconfirmed: COSC 434 today in LT2?", card.title)
        assertTrue(card.body.startsWith("Not confirmed — check the group."))

        // No room at all: nothing to accept, but not nothing to know.
        assertNull(ClassChanges.detect("EB1/CS/23", "COSC 434 venue TBA", slots, monday))
        assertEquals("venue", Consequence.unsettled("COSC 434 venue TBA"))
        assertEquals("time", Consequence.unsettled("434 time will be communicated"))
        assertNull(Consequence.unsettled("COSC 434 is in SRP R403 as usual"))
        val next = Consequence.occurrence("COSC 434", slots, at(monday, 11), null)!!
        assertEquals(at(monday, 13), next.start)
    }

    // --- 6: a class that is not his -------------------------------------------------------------

    @Test
    fun `a word about a class he does not have is said back, never a card`() {
        assertNull(ClassChanges.detect("g", "COSC 999 cancelled today", slots, monday))
        // His unit, but on a day it does not meet.
        val thursday = heard("COSC 434 on Thursday is cancelled")
        assertEquals(monday.plusDays(3), thursday.date)
        val intake = Consequence.intake(thursday, slots, emptyList(), emptyList(), at(monday, 9))
        assertEquals(Consequence.Outcome.NOT_HIS, intake.outcome)
        assertEquals(Consequence.Surface.HEARD, intake.reading.surface)
        assertFalse(intake.keep)
    }

    // --- 7: an extra class ----------------------------------------------------------------------

    @Test
    fun `an extra class is a new commitment, as loud as it is near`() {
        val extra = heard("Make-up class for COSC 472 on Saturday at 9am, BSR401")
        assertEquals(ScheduleChange.Kind.EXTRA, extra.kind)
        val saturday = monday.plusDays(5)
        assertEquals(Consequence.Outcome.NEW, Consequence.intake(extra, slots, emptyList(), emptyList(), at(monday, 9)).outcome)
        assertEquals(Urgency.LOW, Consequence.assess(extra, slots, emptyList(), at(monday, 9)).urgency)
        assertEquals(Urgency.NORMAL, Consequence.assess(extra, slots, emptyList(), at(saturday.minusDays(1), 20)).urgency)
        assertEquals(Urgency.URGENT, Consequence.assess(extra, slots, emptyList(), at(saturday, 7, 0)).urgency)

        // "Moved to Thursday 2pm" for a Monday unit is a class on a day he has none: an extra one.
        val moved = heard("COSC 434 has been moved to Thursday 2pm")
        assertEquals(ScheduleChange.Kind.EXTRA, moved.kind)
        assertEquals(LocalTime.of(14, 0), moved.time)

        // A make-up at the time the class already is: nothing new.
        val same = ScheduleChange(ScheduleChange.Kind.EXTRA, "COSC 434", monday, LocalTime.of(13, 0), null, "g", "x", 0.8)
        assertEquals(Consequence.Outcome.RESTATES, Consequence.intake(same, slots, emptyList(), emptyList(), at(monday, 9)).outcome)
    }

    // --- 8: after the class is over -------------------------------------------------------------

    @Test
    fun `a word about a class that is already over is history`() {
        val late = heard("COSC 434 venue changed to LT2 today")
        val intake = Consequence.intake(late, slots, emptyList(), emptyList(), at(monday, 16, 30))
        assertEquals(Consequence.Outcome.OVER, intake.outcome)
        assertEquals(Urgency.NONE, intake.reading.urgency)
        assertFalse(intake.keep)

        // A card that waited through its class expires: its notification is taken back.
        val card = InterventionEngine.forChange(row(1, late), at(monday, 16, 30), slots)
        assertEquals("expired", card.outcome)
        assertFalse(card.speaks)
        val shown = InterventionRow("change:1", Intervention.TYPE_CHANGE, "COSC 434", "PROPOSED", 4, null, null, null, null, null, null, 0, 0, null)
        assertTrue(InterventionEngine.reconcile(card, shown, at(monday, 16, 30)).cancel)
        // Before and during, it is live.
        assertNull(InterventionEngine.forChange(row(1, late), at(monday, 13, 10), slots).outcome)
    }

    // --- 9: a word he never needs to see right away ---------------------------------------------

    @Test
    fun `a word he never needs right away is a card, never a push`() {
        val far = heard("COSC 435 venue changed to LT2 on Wednesday")
        val card = InterventionEngine.forChange(row(1, far), at(monday, 9), slots)
        assertEquals(Urgency.LOW, card.urgency)
        assertTrue("still a card", card.speaks)
        val delivery = Deliveries.decide(Reconciled(card, card.toRow(null, 0), notify = true, cancel = false), owed = false) { error("the policy is not asked about a card") }
        assertFalse(delivery.notify)
        assertNull(delivery.record)
        // Tuesday evening it is tomorrow's: pushed as an ordinary word.
        assertEquals(Urgency.NORMAL, InterventionEngine.forChange(row(1, far), at(monday.plusDays(1), 20), slots).urgency)

        // A word that says what he already expects is never even a card.
        val usual = heard("COSC 434 venue will be SRP R403 today")
        val restated = Consequence.intake(usual, slots, emptyList(), emptyList(), at(monday, 9))
        assertEquals(Consequence.Outcome.RESTATES, restated.outcome)
        assertEquals(Consequence.Surface.HEARD, restated.reading.surface)
    }

    // --- provenance -------------------------------------------------------------------------------

    @Test
    fun `the card keeps where the word came from, when, and its own words`() {
        val word = heard("COSC 434 will be in LT2 today")
        val card = InterventionEngine.forChange(row(1, word, createdAt = at(monday, 12, 10).toInstant().toEpochMilli()), at(monday, 12, 20), slots)
        assertEquals("From EB1/CS/23: Kelvin at 12:10: “COSC 434 will be in LT2 today” · class at 13:00", card.body)
        assertTrue(card.why.isNotEmpty())
        assertNotNull(card.leaveAt)
        assertEquals("Kelvin", Consequence.who("EB1/CS/23 (3 messages): Kelvin"))
        assertEquals("Silvia", Consequence.who("EB1/CS/23 · Silvia · read by the Dell"))
    }

    @Test
    fun `a room is a room however it is written, and off conflicts with any time or room`() {
        assertTrue(Consequence.sameRoom("LT 2", "lt-2"))
        assertFalse(Consequence.sameRoom("LT2", null))
        val base = ScheduleChange(ScheduleChange.Kind.CANCELLED, "COSC 434", monday, null, null, "g", "x", 0.8)
        val moved = row(1, base.copy(kind = ScheduleChange.Kind.MOVED, time = LocalTime.of(14, 0)))
        assertTrue(Consequence.conflicts(base, moved))
        // A make-up on the day a class is off can be true as well.
        assertFalse(Consequence.conflicts(base, row(2, base.copy(kind = ScheduleChange.Kind.EXTRA, time = LocalTime.of(17, 0)))))
        // Another day, another class.
        assertFalse(Consequence.conflicts(base.copy(date = monday.plusDays(7)), moved))
    }
}
