package com.jarvis.app.brain

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** His 17 Nov on build 686, read off the phone: three tasks, eight rings. One ring per planned slot, his own left alone. */
class SkyeRingsTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 11, 17)
    private fun at(h: Int, m: Int = 0, d: LocalDate = day) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private val project = "Work on COSC 482 — open the computer system project 1 (posted in Saif's group 4t"
    private val group = "Work on COSC 482 — group work"
    private val assignment = "Work on COSC 428 — assignment"

    @Test
    fun aChatsLineIsMadeARow() {
        assertEquals("COSC 482 — open the computer system project 1", SkyeRings.short("COSC 482 — open the computer system project 1 (posted in Saif's group 4th year project🠩"))
        assertEquals("Work on COSC 428 — assignment", SkyeRings.work("COSC 428 — assignment"))
        assertEquals("Buy airtime", SkyeRings.short("Buy airtime"))
        val long = SkyeRings.short("Read the whole of chapter seven of the operating systems text and make notes on every figure")
        assertTrue(long.length <= SkyeRings.SHORT)
        assertFalse(long.endsWith(" "))
    }

    @Test
    fun theRingsLeftBehindOnHisPhoneGoAndOnePerSlotStays() {
        // The Dell's copies (reminder:<id>:<time>) had replaced the phone's rows Skye remembered.
        val rings =
            listOf(
                SkyeRings.Ring("reminder:3e91:t", "going to the gym", at(16, 7)),
                SkyeRings.Ring("reminder:463b:t", project, at(16, 45)),
                SkyeRings.Ring("local:4d4e", "going to the gym right now", at(17, 15)),
                SkyeRings.Ring("reminder:52ed:t", assignment, at(17, 45)),
                SkyeRings.Ring("reminder:cf67:t", assignment, at(19, 30)),
                SkyeRings.Ring("reminder:a47e:t", group, at(20, 30)),
                SkyeRings.Ring("reminder:64b2:t", project, at(22, 0)),
                SkyeRings.Ring("reminder:3793:t", assignment, at(22, 30)),
                SkyeRings.Ring("reminder:2a6a:t", group, at(23, 30)),
                SkyeRings.Ring("reminder:9853:t", project, at(0, 30, day.plusDays(1))),
                SkyeRings.Ring("local:8e98", "Revise COSC 482 at the library or Hillside · library", at(12, 0)),
            )
        // Today's slots: one per task, as the plan now pins them (one before 687 has no words yet).
        val slots = listOf(SkyeRings.Slot(at(16, 45), project), SkyeRings.Slot(at(17, 45), assignment), SkyeRings.Slot(at(20, 30), null))
        val gone = SkyeRings.orphans(rings, slots, emptySet()).map { it.id }.toSet()
        assertEquals(setOf("reminder:cf67:t", "reminder:64b2:t", "reminder:3793:t", "reminder:2a6a:t", "reminder:9853:t"), gone)
        // His own reminders are never Skye's to take off.
        assertTrue(rings.filter { !it.title.startsWith("Work on") }.none { it.id in gone })
    }

    @Test
    fun aRingSheArmedForATaskIsKnownByItsWordsAndMinuteWhateverItsRow() {
        val made = setOf(SkyeRings.made("Call the landlord", at(15)))
        assertTrue(SkyeRings.isSkyes(SkyeRings.Ring("reminder:dell:copy", "Call the landlord", at(15) + 20_000), made))
        // The same words at another time are his.
        assertFalse(SkyeRings.isSkyes(SkyeRings.Ring("local:his", "Call the landlord", at(18)), made))
        // "Work on" with no unit is not her coursework wording.
        assertFalse(SkyeRings.isSkyes(SkyeRings.Ring("local:his", "Work on the bike", at(18)), emptySet()))
        // Two rings at one slot: the phone's row stays, the copy goes.
        val two = listOf(SkyeRings.Ring("reminder:dell", "Call the landlord", at(15)), SkyeRings.Ring("local:a", "Call the landlord", at(15)))
        assertEquals(listOf("reminder:dell"), SkyeRings.orphans(two, listOf(SkyeRings.Slot(at(15), "Call the landlord")), made).map { it.id })
    }

    @Test
    fun aSlotAlreadyRungIsNotArmedAgain() {
        val rings = listOf(SkyeRings.Ring("reminder:dell", assignment, at(17, 45)))
        assertEquals("reminder:dell", SkyeRings.ringFor(rings, SkyeRings.Slot(at(17, 45), assignment))?.id)
        assertNull(SkyeRings.ringFor(rings, SkyeRings.Slot(at(18, 45), assignment)))
        assertNull(SkyeRings.ringFor(rings, SkyeRings.Slot(at(17, 45), group)))
    }

    @Test
    fun hisWordsForTheGym() {
        assertTrue(SkyeRings.gym("going to the gym"))
        assertTrue(SkyeRings.gym("going to the gym right now"))
        assertTrue(SkyeRings.gym("Workout at 5"))
        assertFalse(SkyeRings.gym("Gymnastics club fees"))
    }

    @Test
    fun ringsArmedBefore691ForATaskSheHadPinnedAreFoundByItsTitle() {
        // 691's first evening: "going to the gym right now" had rings at 20:00, 21:00, 23:00 and 00:00 from 686.
        val gym = "going to the gym right now"
        val rings = listOf(at(20), at(21), at(23), at(0, 0, day.plusDays(1))).mapIndexed { i, t -> SkyeRings.Ring("reminder:$i:t", gym, t) } +
            SkyeRings.Ring("local:his", "Call mum", at(21))
        val gone = SkyeRings.orphans(rings, emptyList(), emptySet(), titles = setOf(gym)).map { it.id }
        assertEquals(listOf("reminder:0:t", "reminder:1:t", "reminder:2:t", "reminder:3:t"), gone.sorted())
    }

    @Test
    fun workStopsAtWindDownNotAtALateBedtime() {
        val now = day.atTime(15, 59).atZone(zone)
        assertEquals(day.atTime(21, 30).atZone(zone), DayPlan.dayEnd(now, java.time.LocalTime.of(21, 30), java.time.LocalTime.of(2, 30)))
    }
}
