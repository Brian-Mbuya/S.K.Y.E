package com.jarvis.app.ai

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Brian, 2026-10-29: "they do say the exact time there's high chances of rain, so say when". */
class RainWhenTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val noon = ZonedDateTime.of(2026, 10, 29, 12, 0, 0, 0, zone)

    private fun w(vararg pct: Int) = Weather(noon.toInstant().toEpochMilli(), 24.0, "clear", 14.0, 25.0, pct.take(3).maxOrNull(), pct.maxOrNull(), null, null, null, pct.mapIndexed { i, p -> RainHour(noon.plusHours(i.toLong()).toInstant().toEpochMilli(), p) })

    @Test
    fun `the window and its peak`() {
        assertEquals("rain likely 15:00–18:00, peak 92% at 16:00", w(5, 10, 20, 70, 92, 60, 20).rainWhen(noon.toInstant().toEpochMilli(), zone))
        assertEquals("rain possible around 14:00 (35%)", w(5, 10, 35, 20).rainWhen(noon.toInstant().toEpochMilli(), zone))
        assertNull(w(5, 10, 0).rainWhen(noon.toInstant().toEpochMilli(), zone))
    }

    @Test
    fun `the forecast's hours are read in its own offset`() {
        val body = """{"utc_offset_seconds":10800,"current":{"temperature_2m":24,"weather_code":1},"hourly":{"time":["2026-10-29T15:00","2026-10-29T16:00"],"precipitation_probability":[70,92]},"daily":{"temperature_2m_max":[25,26],"temperature_2m_min":[14,15],"precipitation_probability_max":[92,40]}}"""
        val parsed = WeatherBook.parse(body, noon.toInstant().toEpochMilli())
        assertEquals(noon.withHour(15).toInstant().toEpochMilli(), parsed.rainHours.first().at)
        assertEquals("rain likely 15:00–17:00, peak 92% at 16:00", parsed.rainWhen(noon.toInstant().toEpochMilli(), zone))
    }

    /** Brian, 2026-12-01: "weather has been saying rain for two days now without nothing". */
    @Test
    fun `a high chance with a trace of rain is not rain`() {
        val body = """{"utc_offset_seconds":10800,"current":{"temperature_2m":24,"weather_code":61,"precipitation":0.0},"hourly":{"time":["2026-10-29T15:00","2026-10-29T16:00"],"precipitation_probability":[70,92],"precipitation":[0.1,0.0]},"daily":{"temperature_2m_max":[25,26],"temperature_2m_min":[14,15],"precipitation_probability_max":[92,80],"precipitation_sum":[0.2,6.5]}}"""
        val parsed = WeatherBook.parse(body, noon.toInstant().toEpochMilli())
        assertEquals("cloudy", parsed.now)
        assertNull(parsed.rainWhen(noon.toInstant().toEpochMilli(), zone))
        assertEquals(25, parsed.rainToday)
        // Tomorrow has real rain forecast: the chance stands.
        assertEquals(80, parsed.rainTomorrow)
    }
}
