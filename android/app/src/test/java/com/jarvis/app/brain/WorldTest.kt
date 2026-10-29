package com.jarvis.app.brain

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-11, Brian: "enhance the model so they know what real world stuff is, like church and campus". */
class WorldTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    private fun at(place: String?, now: ZonedDateTime, ageMin: Long = 5, commitment: Commitment? = null, gymLive: Boolean = false) =
        Situation(
            now = now,
            place = place,
            placeKind = PlaceCapabilities.kindOf(place),
            placeBasis = "spot",
            placeAgeMinutes = ageMin,
            classState = null,
            commitment = commitment,
            justEnded = null,
            stillThere = false,
            gymLive = gymLive,
            occupiedBy = null,
        )

    private val sunday1040 = ZonedDateTime.of(2026, 10, 11, 10, 40, 0, 0, zone)

    @Test
    fun `at church on a Sunday morning he is in the service, and the phone keeps quiet`() {
        val r = World.read(at("PCEA_CHUKA_PARISH", sunday1040))!!
        assertEquals("CHURCH", r.kind.key)
        assertTrue(r.quiet)
        assertEquals("At church: most likely in the Sunday service; the phone keeps quiet; lunch usually follows.", r.line)
    }

    @Test
    fun `his own block names the hour`() {
        val block = Commitment("Church", sunday1040.withHour(10).withMinute(0), sunday1040.withHour(13).withMinute(0), "CHURCH", "weekly")
        assertEquals("At church: in church until 13:00; the phone keeps quiet; lunch usually follows.", World.read(at("CHURCH", sunday1040, commitment = block))!!.line)
    }

    @Test
    fun `the gym expects a racing pulse, home at night is in for the night`() {
        val gym = World.read(at("GYM", sunday1040, gymLive = true))!!
        assertFalse(gym.quiet)
        assertTrue(gym.line.contains("the session is under way") && gym.line.contains("a high pulse is expected here"))
        assertEquals("At home: in for the night.", World.read(at("HOME", sunday1040.withHour(23)))!!.line)
    }

    @Test
    fun `the library and a hospital are quiet, a cafe and the market are not`() {
        assertTrue(World.read(at("LIBRARY", sunday1040))!!.quiet)
        assertTrue(World.read(at("Chuka District Hospital", sunday1040))!!.quiet)
        assertFalse(World.read(at("EATERY", sunday1040))!!.quiet)
        assertFalse(World.read(at("MARKET", sunday1040))!!.quiet)
    }

    @Test
    fun `an old place or an unknown one reads as nothing`() {
        assertNull(World.read(at("CHURCH", sunday1040, ageMin = 120)))
        assertNull(World.read(at("Mama's place", sunday1040)))
        assertNull(World.read(at(null, sunday1040)))
    }

    @Test
    fun `names say their kind, the campus cafeteria stays campus`() {
        assertEquals("HOSPITAL", PlaceKinds.kindOfName("Chuka District Hospital"))
        assertEquals("HOSPITAL", PlaceKinds.kindOfName("Goodlife Pharmacy"))
        assertEquals("EATERY", PlaceKinds.kindOfName("Mama Oliech Restaurant"))
        assertEquals("EATERY", PlaceKinds.kindOfName("Kenchic Hotel"))
        assertEquals("STAGE", PlaceKinds.kindOfName("Chuka Stage"))
        assertEquals("FIELD", PlaceKinds.kindOfName("Chuka Stadium"))
        assertEquals("CAMPUS", PlaceKinds.kindOfName("Chuka University Cafeteria"))
        // The stage is in town: being there is no trip to town.
        assertEquals("TOWN", PlaceAreas.area("STAGE"))
    }

    @Test
    fun `the planner reads the same table`() {
        assertTrue(PlaceCapabilities.forbids("CHURCH", Doing.STUDY))
        assertTrue(PlaceCapabilities.forbids("HOSPITAL", Doing.GYM))
        assertFalse(PlaceCapabilities.forbids("EATERY", Doing.MEAL))
        assertTrue(World.PICKABLE.containsAll(listOf("HOME", "CHURCH", "HOSPITAL", "EATERY", "STAGE", "FIELD")))
    }
}
