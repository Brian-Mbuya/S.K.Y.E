package com.jarvis.app.brain

import com.jarvis.app.sensors.NamedSpot
import com.jarvis.app.sensors.Sensors
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * His places as they are on his phone (the dump of 2026-10-12: home, library, campus and the gym, each r=150),
 * put through the worker's own steps — [PlaceResolver.resolve] then [PlaceDwell.step], a tick every few minutes —
 * with the fixes a phone really gets indoors: ±30–60 m, wandering. The library and the gym are 120 m apart.
 */
class HardPlacesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val home = NamedSpot("home", -0.3223, 37.6532, 150, "HOME")
    private val library = NamedSpot("library", -0.3189, 37.6578, 150, "LIBRARY")
    private val campus = NamedSpot("campus", -0.3208, 37.6542, 150, "CAMPUS")
    private val gym = NamedSpot("gym", -0.3200, 37.6580, 150, "GYM")
    private val spots = listOf(home, library, campus, gym)

    /** A fix [metres] from [spot] in a random direction, good to ±[acc]. */
    private fun near(spot: NamedSpot, metres: Double, acc: Int, at: Long, rnd: Random): Sensors.Fix {
        val a = rnd.nextDouble(0.0, 2 * Math.PI)
        val dLat = metres * cos(a) / 111_320.0
        val dLon = metres * sin(a) / 111_320.0
        return Sensors.Fix(spot.lat + dLat, spot.lon + dLon, acc, at - 30_000L, "fused")
    }

    /** Runs the ticks like the worker does; returns the places he was counted at, in order. */
    private fun run(start: Long, ticks: List<Sensors.Fix?>, everyMs: Long, first: String): List<String> {
        var last: Pair<String, Long>? = first to start
        var pending: Pair<String, Long>? = null
        val visits = mutableListOf(first)
        ticks.forEachIndexed { i, fix ->
            val now = start + (i + 1) * everyMs
            val sensed = PlaceResolver.resolve(now, null, emptyMap(), fix?.copy(atMillis = now - 30_000L), spots, last)
            val step = PlaceDwell.step(last?.first, pending, sensed, now)
            pending = step.pending
            if (!step.holding) {
                val place = step.place
                // As the worker: a change is logged; the last place is re-dated only by a reading that is not history.
                if ((place ?: "NOWHERE") != visits.last()) visits += place ?: "NOWHERE"
                if (place != null && sensed?.basis != "history") last = place to now
            }
        }
        return visits
    }

    @Test
    fun `an afternoon in the library is not a gym visit, however the fix wanders`() {
        val start = ZonedDateTime.of(2026, 10, 12, 13, 0, 0, 0, zone).toInstant().toEpochMilli()
        for (seed in 1..40) {
            val rnd = Random(seed)
            // Indoors the error leans one way for the whole sitting (the same walls, the same towers): a bias of
            // 50–80 m in one direction, and a little noise about it.
            val bearing = rnd.nextDouble(0.0, 2 * Math.PI)
            val bias = rnd.nextDouble(50.0, 80.0)
            val leaning = NamedSpot("lean", library.lat + bias * cos(bearing) / 111_320.0, library.lon + bias * sin(bearing) / 111_320.0, 0, "X")
            val ticks = (1..36).map { near(leaning, rnd.nextDouble(0.0, 15.0), rnd.nextInt(40, 61), 0L, rnd) }
            val visits = run(start, ticks, 5 * 60_000L, "LIBRARY")
            assertEquals("seed $seed: $visits", listOf("LIBRARY"), visits)
        }
    }

    @Test
    fun `walking over to the gym is the gym, once he stays`() {
        val start = ZonedDateTime.of(2026, 10, 12, 16, 0, 0, 0, zone).toInstant().toEpochMilli()
        val rnd = Random(7)
        val ticks = List(3) { near(library, 20.0, 30, 0L, rnd) } + List(8) { near(gym, 15.0, 20, 0L, rnd) }
        assertEquals(listOf("LIBRARY", "GYM"), run(start, ticks, 5 * 60_000L, "LIBRARY"))
    }

    @Test
    fun `a night at home with rough cell fixes stays home`() {
        val start = ZonedDateTime.of(2026, 10, 12, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        val rnd = Random(3)
        // ±900–2,900 m cell fixes, off by up to half their own error: never a place of their own, and home holds
        // on them for its three hours (ROUGH_HOLD_MINUTES); after that it is "don't know", never somewhere else.
        val ticks = (1..32).map { val acc = rnd.nextInt(900, 2901); near(home, rnd.nextDouble(0.0, acc * 0.5), acc, 0L, rnd) }
        val visits = run(start, ticks, 15 * 60_000L, "HOME")
        assertTrue(visits.toString(), visits.all { it == "HOME" || it == "NOWHERE" })
        assertEquals(visits.toString(), listOf("HOME", "NOWHERE"), visits)
        // And a ±100 m network fix, as his phone had at 05:25 on 10-12, keeps him home all night.
        val network = (1..32).map { near(home, rnd.nextDouble(0.0, 90.0), 100, 0L, rnd) }
        assertEquals(listOf("HOME"), run(start, network, 15 * 60_000L, "HOME"))
    }

    /** 2026-11-24, 16:18: at the library (inside campus, both r=150) a ±20 m fix nearer campus's centre said CAMPUS. */
    @Test
    fun `a fix inside the library on campus is the library, not campus`() {
        val lib = NamedSpot("library", -0.3191, 37.6572, 150, "LIBRARY")
        val uni = NamedSpot("CHUKA UNI", -0.3200, 37.6560, 400, "CAMPUS")
        val now = 1_000_000_000L
        // 60 m from the library's centre, towards campus's centre.
        val fix = Sensors.Fix(-0.31950, 37.65676, 20, now - 30_000L, "fused")
        val r = PlaceResolver.resolve(now, null, emptyMap(), fix, listOf(uni, lib), "LIBRARY" to now - 600_000L)
        assertEquals("LIBRARY", r?.place)
    }
}
