package com.jarvis.app.brain

import com.jarvis.app.data.local.PlaceCandidateRow
import com.jarvis.app.data.local.TravelRow
import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Sensors
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The place by rule, the candidate by dwell, the trip by median (acceptance 3, 4, 15). */
class PlacesAndTravelTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val noon = ZonedDateTime.of(2026, 9, 21, 12, 0, 0, 0, nairobi)
    private val now = noon.toInstant().toEpochMilli()
    private val chuka = NamedSpot("campus", -0.3350, 37.6500, 150, "CAMPUS")

    @Test
    fun `a named wifi wins, then a named spot by the fix, then recent history, then nothing`() {
        val wifi = PlaceResolver.resolve(now, "Brian", mapOf("Brian" to "HOME"), null, emptyList(), null)!!
        assertEquals("HOME" to "wifi", wifi.place to wifi.basis)
        val near = Sensors.Fix(-0.3352, 37.6501, 20, now - 5 * 60_000L, "fused")
        val spot = PlaceResolver.resolve(now, "Chuka_Guest", emptyMap(), near, listOf(chuka), null)!!
        assertEquals("CAMPUS" to "spot", spot.place to spot.basis)
        val stale = Sensors.Fix(-0.3352, 37.6501, 20, now - 2 * 60 * 60_000L, "fused")
        val history = PlaceResolver.resolve(now, null, emptyMap(), stale, listOf(chuka), "HOME" to now - 20 * 60_000L)!!
        assertEquals("HOME" to "history", history.place to history.basis)
        assertNull(PlaceResolver.resolve(now, null, emptyMap(), stale, listOf(chuka), "HOME" to now - 60 * 60_000L))
    }

    @Test
    fun `a new wifi becomes a candidate after half an hour on it, with the fix remembered`() {
        val fix = Sensors.Fix(-0.30, 37.60, 30, now, "fused")
        val first = PlaceResolver.candidate(null, "JavaHouse", fix, now)
        assertFalse(PlaceResolver.worthAsking(first, now))
        val second = PlaceResolver.candidate(first, "JavaHouse", null, now + 35 * 60_000L)
        assertTrue(PlaceResolver.worthAsking(second, now + 35 * 60_000L))
        assertEquals(-0.30, second.lat!!, 1e-9)
        // A day later it starts over: the same café twice is not a home.
        val later = PlaceResolver.candidate(second, "JavaHouse", null, now + 2 * 24 * 60 * 60_000L)
        assertEquals(1, later.samples)
        assertFalse(PlaceResolver.worthAsking(PlaceCandidateRow("x", null, null, now, now + 60 * 60_000L, 5, declined = true), now))
    }

    @Test
    fun `trips come from the place log and the estimate is a median that prefers the same slot`() {
        val log =
            listOf(
                now - 60 * 60_000L to "HOME",
                now - 45 * 60_000L to "HOME",
                now - 20 * 60_000L to "CAMPUS", // left home ~12:15 → 25 min
                now to "CAMPUS",
                now + 181 * 60_000L to "HOME", // three hours and more later: not a trip
            )
        val trips = TravelTimeEstimator.transitions(log, nairobi)
        assertEquals(listOf("HOME→CAMPUS 25"), trips.map { "${it.fromPlace}→${it.toPlace} ${it.minutes}" })

        fun trip(minutes: Int, hour: Int, daysAgo: Long) =
            TravelRow(fromPlace = "HOME", toPlace = "CAMPUS", minutes = minutes, departedAt = noon.withHour(hour).minusDays(daysAgo).toInstant().toEpochMilli(), dayOfWeek = noon.minusDays(daysAgo).dayOfWeek.value, hour = hour)
        val history = listOf(trip(60, 18, 1), trip(20, 12, 7), trip(22, 12, 14), trip(18, 13, 21), trip(30, 8, 2))
        // Monday noon: the three trips near noon on Mondays are the slot.
        assertEquals(20, TravelTimeEstimator.estimate(history, "HOME", "CAMPUS", noon).minutes)
        assertEquals("same day and hour", TravelTimeEstimator.estimate(history, "HOME", "CAMPUS", noon).basis)
        // No history for the pair: the default, and it says so.
        val none = TravelTimeEstimator.estimate(history, "HOSTEL", "CAMPUS", noon)
        assertEquals(10, none.minutes)
        assertFalse(none.learned)
    }

    @Test
    fun `getting-ready time is learned from prepare to travelling, after three classes`() {
        fun row(at: Long, ref: String, state: ClassState) =
            com.jarvis.app.data.local.EventRow(at = at, type = EventType.CLASS_STATE, refId = ref, context = EventLog.json(mapOf("state" to state.name)), outcome = null)
        val events =
            (1..3).flatMap { i ->
                val base = now - i * 86_400_000L
                listOf(row(base, "class:C:$i", ClassState.PREPARE), row(base + 15 * 60_000L, "class:C:$i", ClassState.TRAVELLING))
            }
        assertEquals(15, BehaviorAnalytics.prepareMinutes(events))
        assertEquals(ScheduleEngine.DEFAULT_PREPARE_MINUTES, BehaviorAnalytics.prepareMinutes(events.take(4)))
    }

    // --- 2026-09-23: "Library is in campus", and a walk is not 47 minutes ------------------

    // Brian's real spots: home at the hostel block, the campus gate ~460 m away.
    private val home = NamedSpot("home", -0.32231, 37.65315, 150, "HOME")
    private val campus = NamedSpot("campus", -0.31986, 37.65647, 150, "CAMPUS")

    @Test
    fun `the library is campus - no trip to a class from there`() {
        assertEquals("CAMPUS", PlaceAreas.area("LIBRARY"))
        assertTrue(PlaceAreas.onCampus("library"))
        val walk = TravelTimeEstimator.estimate(emptyList(), "LIBRARY", "CAMPUS", noon)
        assertEquals(PlaceAreas.ON_CAMPUS_WALK_MINUTES, walk.minutes)
        // Library → lecture hall is not logged as a trip at all.
        val trips = TravelTimeEstimator.transitions(listOf(now - 30 * 60_000L to "LIBRARY", now - 10 * 60_000L to "CAMPUS"), nairobi)
        assertTrue(trips.toString(), trips.isEmpty())
    }

    @Test
    fun `a class from the library is arrived, not leave-by`() {
        val slot = ScheduleEngine.Slot("COSC 435", "BSL303", noon.withHour(13), noon.withHour(16))
        val event = ScheduleEngine.resolve(slot, noon.withHour(12).withMinute(30), "LIBRARY", now, emptyList(), emptyMap(), null, 20)
        assertEquals(ClassState.ARRIVED, event.state)
    }

    @Test
    fun `a learned 47-minute walk is capped by the map`() {
        val priors = PlaceAreas.priors(listOf(home, campus))
        val walk = priors.getValue("HOME" to "CAMPUS")
        assertTrue("home to the gate is a short walk: $walk", walk in 8..15)
        // Three Wednesdays that "took" 47 min because campus Wi-Fi joins inside the building.
        val learned = (1L..3L).map { w ->
            TravelRow(fromPlace = "HOME", toPlace = "CAMPUS", minutes = 47, departedAt = noon.minusWeeks(w).toInstant().toEpochMilli(), dayOfWeek = noon.dayOfWeek.value, hour = 12)
        }
        val estimate = TravelTimeEstimator.estimate(learned, "HOME", "CAMPUS", noon, priors)
        assertEquals(walk, estimate.minutes)
        assertTrue(estimate.basis, estimate.basis.startsWith("map"))
        // Without spots, still no more than twice the default.
        assertTrue(TravelTimeEstimator.estimate(learned.map { it.copy(minutes = 95) }, "HOME", "CAMPUS", noon).minutes <= 50)
    }

    @Test
    fun `a rough fix places nobody, and the nearest spot wins`() {
        // Tuesday 16:28: a network fix good to ±2.9 km.
        val rough = Sensors.Fix(-0.29848, 37.66177, 2918, now - 60_000L, "network")
        assertNull(PlaceResolver.resolve(now, null, emptyMap(), rough, listOf(NamedSpot("lib", -0.29848, 37.66177, 150, "LIBRARY")), null))
        assertFalse(PlaceResolver.goodForSpot(rough, now))
        // Two overlapping campus spots: the closer one is the answer.
        val library = NamedSpot("library", -0.31950, 37.65660, 150, "LIBRARY")
        val atLibrary = Sensors.Fix(-0.31952, 37.65661, 12, now - 60_000L, "gps")
        assertEquals("LIBRARY", PlaceResolver.resolve(now, null, emptyMap(), atLibrary, listOf(campus, library), null)!!.place)
    }
}
