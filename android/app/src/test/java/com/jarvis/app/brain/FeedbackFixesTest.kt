package com.jarvis.app.brain

import com.jarvis.app.ai.Weather
import com.jarvis.app.watch.WatchHusk
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brian's feedback on 464 (2026-10-19): the watch's steps, today's weather in the brief, an alert for rain. */
class FeedbackFixesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private fun at(h: Int) = ZonedDateTime.of(2026, 10, 20, h, 10, 0, 0, zone)

    private fun weather(rain3h: Int?, rainToday: Int?, now: String? = "partly cloudy") = Weather(0L, 20.4, now, 14.2, 24.9, rain3h, rainToday, null, null, null)

    @Test
    fun `the brief says today's forecast every morning, rain or not`() {
        assertEquals("Today 14–24°, partly cloudy now, little chance of rain (10%)", weather(5, 10).todayLine())
        assertEquals("Today 14–24°, partly cloudy now, rain likely later (71%) — take an umbrella", weather(20, 71).todayLine())
        assertEquals("Today 14–24°, light rain now, rain likely soon (80% in the next 3 h) — take an umbrella", weather(80, 90, "light rain").todayLine())
    }

    @Test
    fun `rain coming is said once a part of the day while he is up`() {
        val n = BodySense.rainAhead(at(8), awake = true, weatherNow = "overcast", rainNext3h = 70)!!
        assertEquals("rain-ahead:2026-10-20:morning", n.key)
        assertEquals("Rain coming in the next 3 hours", n.title)
        assertEquals("rain-ahead:2026-10-20:afternoon", BodySense.rainAhead(at(14), true, "overcast", 70)!!.key)
        assertNull(BodySense.rainAhead(at(8), awake = false, weatherNow = "overcast", rainNext3h = 70))
        assertNull(BodySense.rainAhead(at(23), true, "overcast", 90))
        assertNull(BodySense.rainAhead(at(8), true, "overcast", 40))
    }

    @Test
    fun `a linked watch that stops answering its step counter is dialled again`() {
        val stale = 40 * 60_000L
        val t = 1_792_000_000_000L
        // Ready and answered ten minutes ago: fine.
        assertFalse(WatchHusk.stale(ready = true, readyAt = t, stepsAt = t + 50 * 60_000L, dialledAt = t, now = t + 60 * 60_000L, staleMs = stale))
        // Ready all day, never answered since it was made: a husk.
        assertTrue(WatchHusk.stale(ready = true, readyAt = t, stepsAt = 0, dialledAt = t, now = t + 3 * 60 * 60_000L, staleMs = stale))
        // Connected but never ready, long after the dial.
        assertTrue(WatchHusk.stale(ready = false, readyAt = 0, stepsAt = 0, dialledAt = t, now = t + 45 * 60_000L, staleMs = stale))
        assertFalse(WatchHusk.stale(ready = false, readyAt = 0, stepsAt = 0, dialledAt = t, now = t + 5 * 60_000L, staleMs = stale))
    }
}
