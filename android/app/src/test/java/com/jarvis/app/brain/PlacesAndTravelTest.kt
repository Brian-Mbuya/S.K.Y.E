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

    // --- 2026-09-23 evening: "i was in the library … but the locations are way different" -----

    // Brian's real library spot, and his Wednesday 16:00 class.
    private val library = NamedSpot("library", -0.3189, 37.6578, 150, "LIBRARY")
    private val wednesday = ZonedDateTime.of(2026, 9, 23, 0, 0, 0, 0, nairobi)
    private val cosc464 = ScheduleEngine.Slot("COSC 464", "SRP B01A", wednesday.withHour(16), wednesday.withHour(19))

    private fun at464(h: Int, m: Int, place: String?, fix: Sensors.Fix? = null, venues: Map<String, NamedSpot> = emptyMap()) =
        ScheduleEngine.resolve(
            cosc464, wednesday.withHour(h).withMinute(m), place, wednesday.withHour(h).withMinute(m).toInstant().toEpochMilli(),
            emptyList(), emptyMap(), "LIBRARY", 20, venues = venues, fix = fix, spots = listOf(home, library),
        )

    @Test
    fun `the library is not the room - get ready and leave now come in time`() {
        // Room not learned: a ten-minute walk and the margin — leave 15:40, get ready 15:20.
        val early = at464(15, 25, "LIBRARY")
        assertEquals(ClassState.PREPARE, early.state)
        assertEquals("15:40", early.leaveAt.toLocalTime().toString())
        assertEquals(ClassState.LEAVE_NOW, at464(15, 41, "LIBRARY").state)
        // Still in the library once it started: late, then missed — never "arrived".
        assertEquals(ClassState.RUNNING_LATE, at464(16, 5, "LIBRARY").state)
        assertEquals(ClassState.MISSED, at464(16, 25, "LIBRARY").state)
        // The notification he gets at 15:25 is the get-ready one, level 1, with the walk in it.
        val iv = InterventionEngine.forClass(early, "LIBRARY", wednesday.withHour(15).withMinute(25))!!
        assertEquals("Get ready for COSC 464", iv.title)
        assertTrue(iv.body, iv.body.contains("Leave by 15:40"))
    }

    @Test
    fun `a missed class steps aside for the next one that can still be made`() {
        val slots =
            listOf(
                com.jarvis.app.data.local.CachedSlot("w1", "c435", "COSC 435", "", 2, "13:00", "16:00", "BSL303", "Africa/Nairobi"),
                com.jarvis.app.data.local.CachedSlot("w2", "c464", "COSC 464", "", 2, "16:00", "19:00", "SRP B01A", "Africa/Nairobi"),
            )
        val at = wednesday.withHour(15).withMinute(25)
        val e = ScheduleEngine.current(slots, at, "LIBRARY", at.toInstant().toEpochMilli(), emptyList(), departurePlaceOf = { "LIBRARY" }, spots = listOf(home, library))!!
        assertEquals("COSC 464", e.code)
        assertEquals(ClassState.PREPARE, e.state)
        // With nothing after it, the missed class is the day's outcome.
        val late = wednesday.withHour(19).withMinute(30)
        assertNull(ScheduleEngine.current(slots, late, "HOME", late.toInstant().toEpochMilli(), emptyList()))
        val only = ScheduleEngine.current(slots.take(1), at, "LIBRARY", at.toInstant().toEpochMilli(), emptyList(), departurePlaceOf = { "LIBRARY" })!!
        assertEquals(ClassState.MISSED, only.state)
    }

    @Test
    fun `a room is learned from sharp fixes in class, and then the map times the walk`() {
        // Three Wednesdays in SRP B01A, one stray fix from the canteen.
        val fixes = listOf(-0.32105 to 37.66090, -0.32110 to 37.66084, -0.32101 to 37.66095, -0.31800 to 37.65500)
        val room = VenueBook.centre("SRP B01A", fixes)!!
        assertEquals(-0.32105, room.lat, 0.0001)
        val venues = mapOf(VenueBook.key("SRP B01A") to room)
        // From the library the room is ~390 m: longer than the flat campus walk.
        val e = at464(15, 10, "LIBRARY", fix = Sensors.Fix(-0.3189, 37.6578, 20, wednesday.withHour(15).withMinute(10).toInstant().toEpochMilli(), "fused"), venues = venues)
        assertTrue(e.travel.basis, e.travel.basis.startsWith("map"))
        assertTrue("${e.travel.minutes}", e.travel.minutes in 7..12)
        // A sharp fix in the room is the class; the same fix in the library is not.
        val inside = Sensors.Fix(-0.32104, 37.66091, 15, wednesday.withHour(16).withMinute(5).toInstant().toEpochMilli(), "gps")
        assertEquals(ClassState.IN_CLASS, at464(16, 5, "CAMPUS", fix = inside, venues = venues).state)
        assertEquals(ClassState.RUNNING_LATE, at464(16, 5, "LIBRARY", fix = Sensors.Fix(-0.3189, 37.6578, 15, wednesday.withHour(16).withMinute(5).toInstant().toEpochMilli(), "gps"), venues = venues).state)
        // "SRP B01A" and "srp b01a" are one room; one fix alone teaches nothing.
        assertEquals(VenueBook.key("SRP B01A"), VenueBook.key("srp  b01a"))
        assertNull(VenueBook.centre("X", fixes.take(1)))
    }

    @Test
    fun `a room is only learned in class and never from one of his other places`() {
        val t = wednesday.withHour(16).withMinute(20).toInstant().toEpochMilli()
        val sharp = Sensors.Fix(-0.32104, 37.66091, 15, t, "gps")
        assertTrue(VenueBook.learnable(sharp, t, running = true, spots = listOf(home, library)))
        assertFalse(VenueBook.learnable(sharp, t, running = false, spots = listOf(home, library)))
        assertFalse(VenueBook.learnable(sharp.copy(accuracyM = 120), t, running = true, spots = emptyList()))
        // Sitting in the library during the class teaches nothing about the room.
        assertFalse(VenueBook.learnable(Sensors.Fix(-0.3189, 37.6578, 15, t, "gps"), t, running = true, spots = listOf(home, library)))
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
    fun `sitting in the library, rough fixes keep the place instead of flickering`() {
        // 23 Sep, 15:46–16:00: a ±2.9 km cell fix pinned 2.3 km north, while he sat in the library.
        val t = now
        val cell = Sensors.Fix(-0.29848, 37.66177, 2900, t - 60_000L, "fused")
        val kept = PlaceResolver.resolve(t, null, emptyMap(), cell, listOf(home, library), "LIBRARY" to t - 40 * 60_000L)!!
        assertEquals("LIBRARY" to "history", kept.place to kept.basis)
        // A rough fix that cannot contain the library ends it.
        val faraway = Sensors.Fix(-0.40000, 37.70000, 800, t - 60_000L, "fused")
        assertNull(PlaceResolver.resolve(t, null, emptyMap(), faraway, listOf(home, library), "LIBRARY" to t - 40 * 60_000L))
        // A sharp fix outside every spot: he has left (walking home at 16:20).
        val walking = Sensors.Fix(-0.32020, 37.65556, 45, t - 30_000L, "fused")
        assertNull(PlaceResolver.resolve(t, null, emptyMap(), walking, listOf(home, library), "LIBRARY" to t - 10 * 60_000L))
        // Campus Wi-Fi plus a sharp fix in the library is the library.
        val inLibrary = Sensors.Fix(-0.31888, 37.65776, 16, t - 30_000L, "fused")
        val refined = PlaceResolver.resolve(t, "Chuka_UNI", mapOf("Chuka_UNI" to "CAMPUS"), inLibrary, listOf(home, library), null)!!
        assertEquals("LIBRARY", refined.place)
        // But home Wi-Fi is home, whatever a stale fix says.
        assertEquals("HOME", PlaceResolver.resolve(t, "Brian", mapOf("Brian" to "HOME"), inLibrary, listOf(home, library), null)!!.place)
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

    @Test
    fun `home known by its network is not claimed off it, nor on a rough fix with nothing to check it against`() {
        // 29 Oct 17:07: Skye said "home" while he was across town on mobile data.
        val nets = mapOf("Brian" to "HOME")
        val rough = Sensors.Fix(-0.40, 37.70, 2500, now - 60_000L, "fused")
        assertNull(PlaceResolver.resolve(now, "Chuka_Guest", nets, null, emptyList(), "HOME" to now - 5 * 60_000L))
        assertNull(PlaceResolver.resolve(now, null, nets, rough, emptyList(), "HOME" to now - 30 * 60_000L))
        assertNull(PlaceResolver.resolve(now, null, nets, null, emptyList(), "HOME" to now - 30 * 60_000L))
        assertEquals("HOME", PlaceResolver.resolve(now, null, nets, null, emptyList(), "HOME" to now - 5 * 60_000L)?.place)
        // A place with no spot: a rough fix holds it only as long as history does, not three hours.
        assertNull(PlaceResolver.resolve(now, null, emptyMap(), rough, emptyList(), "GYM" to now - 60 * 60_000L))
    }
}
