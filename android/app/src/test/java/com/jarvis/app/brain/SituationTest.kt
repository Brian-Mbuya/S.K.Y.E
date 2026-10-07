package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.WeeklyBlock
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone 1 (2026-10-07): the situation is read before the day is planned, and places say what
 * they allow. The repair notes' scenarios A, B, H, I, J and T, through the real planner pieces.
 */
class SituationTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val sunday = ZonedDateTime.of(2026, 10, 4, 0, 0, 0, 0, zone) // a Sunday
    private val church = WeeklyBlock("Church", DayOfWeek.SUNDAY, LocalTime.of(10, 0), LocalTime.of(13, 0), "CHURCH")

    private fun at(h: Int, m: Int = 0) = sunday.withHour(h).withMinute(m)

    private fun read(now: ZonedDateTime, place: String?, placeAgeMin: Long = 2) =
        SituationReader.read(now, place, "wifi", now.minusMinutes(placeAgeMin).toInstant().toEpochMilli(), listOf(church), emptyList(), null, false)

    private fun revisionAt(h: Int, m: Int = 0, minutes: Long = 90) = RoutineItem("revision", "Revision", at(h, m), at(h, m).plusMinutes(minutes), null)

    private fun churchItem() = RoutineItem("weekly:Church", "Church", at(10), at(13), "CHURCH")

    @Test
    fun `A - Sunday 11 00 at church - church occupies the period, no revision, no gym`() {
        val s = read(at(11), "PCEA_CHUKA_PARISH")
        assertEquals("CHURCH", s.placeKind)
        assertNotNull(s.commitment)
        assertTrue(s.occupiedBy!!.startsWith("Church occupies this period"))
        assertTrue(s.forbids(Doing.STUDY))
        assertTrue(s.forbids(Doing.GYM))
        assertTrue(s.forbids(Doing.DEEP_WORK))
        // The fused read holds him too: his own commitment, not "available".
        val a = Assessor.assess(perception(at(11), "PCEA_CHUKA_PARISH", commitment = s.occupiedBy))
        assertEquals(Availability.OCCUPIED, a.availability.value)
    }

    @Test
    fun `B - after church revision waits while he is still there, and comes once he has left`() {
        // 13:05, still at church: the 13:00 revision is pushed past now, with the reason.
        val still = read(at(13, 5), "CHURCH")
        assertTrue(still.stillThere)
        val (held, moves) = AdaptivePlan.replan(listOf(churchItem(), revisionAt(13)), emptyList(), at(13, 5), emptySet(), LocalTime.of(21, 0), SituationReader.occupied(still))
        val rev = held.first { it.key == "revision" }
        assertTrue("revision moved past now: ${rev.start}", rev.start.isAfter(at(13, 5)))
        assertTrue(moves.single().reason, moves.single().reason.contains("still at church"))
        // 13:40, home: nothing holds it.
        val home = read(at(13, 40), "HOME")
        assertFalse(home.stillThere)
        assertNull(home.occupiedBy)
        assertTrue(SituationReader.occupied(home).isEmpty())
    }

    @Test
    fun `H and I - the library allows revision, church does not`() {
        assertFalse(read(at(15), "LIBRARY").forbids(Doing.STUDY))
        assertTrue(read(at(15), "LIBRARY").forbids(Doing.GYM))
        assertTrue(read(at(15), "CHURCH").forbids(Doing.STUDY))
        // A place he named himself that says no kind forbids nothing.
        assertFalse(read(at(15), "MAMAS_PLACE").forbids(Doing.STUDY))
    }

    @Test
    fun `J - in town or at the market errands are allowed, study is not assumed`() {
        val market = read(at(15), "MARKET")
        assertFalse(market.forbids(Doing.ERRANDS))
        assertTrue(market.forbids(Doing.STUDY))
        val only = SituationReader.occupied(market).single()
        assertEquals(setOf(Doing.STUDY), only.only)
        // The shopping stays where it is; the revision waits.
        val chore = RoutineItem("chore:shopping", "Shopping", at(15), at(15, 45), "TOWN")
        val (plan, _) = AdaptivePlan.replan(listOf(chore, revisionAt(15)), emptyList(), at(15, 5), emptySet(), LocalTime.of(21, 0), listOf(only))
        assertEquals(at(15), plan.first { it.key == "chore:shopping" }.start)
        assertTrue(plan.first { it.key == "revision" }.start.isAfter(at(15, 5)))
    }

    @Test
    fun `T - a place change moves the plan, and a stale place moves nothing`() {
        val atChurch = SituationReader.occupied(read(at(15), "CHURCH"))
        val atHome = SituationReader.occupied(read(at(15), "HOME"))
        assertTrue(atChurch.isNotEmpty())
        assertTrue(atHome.isEmpty())
        // Seen at church three hours ago is history, not where he is.
        assertTrue(SituationReader.occupied(read(at(15), "CHURCH", placeAgeMin = 180)).isEmpty())
    }

    @Test
    fun `church and market are kinds of place, and the market is in town`() {
        assertEquals("CHURCH", PlaceKinds.kindOfName("PCEA Chuka Parish"))
        assertEquals("CHURCH", PlaceKinds.kindOfName("ACK St Andrews"))
        assertEquals("MARKET", PlaceKinds.kindOfName("Naivas Supermarket"))
        assertEquals("TOWN", PlaceAreas.area("MARKET"))
        assertEquals("TOWN", PlaceAreas.forDell("MARKET"))
        assertEquals("UNKNOWN", PlaceAreas.forDell("CHURCH"))
    }

    @Test
    fun `an activity Jarvis cannot read is not free time`() {
        val a = Assessor.assess(perception(ZonedDateTime.of(2026, 10, 5, 15, 0, 0, 0, zone), "MAMAS_PLACE"))
        assertEquals(Activity.UNKNOWN, a.activity.value)
        assertEquals(Availability.UNKNOWN, a.availability.value)
    }

    private fun perception(now: ZonedDateTime, place: String?, commitment: String? = null) =
        Perception(
            now = now, place = place, placeAt = now.minusMinutes(60).toInstant().toEpochMilli(), screenOn = false, lastInteractiveAt = null, screenOnMinutes = null,
            charging = false, watchConnected = false, heartRate = null, heartRateAt = null, classState = null, gymActive = false, gymConfirmed = false,
            revisionLive = false, wake = LocalTime.of(7, 0), bedtime = LocalTime.of(23, 30), windDown = LocalTime.of(22, 30), commitment = commitment,
        )
}
