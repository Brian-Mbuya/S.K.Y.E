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
}
