package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Sensors
import com.jarvis.app.watch.WatchLine
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Everything the wrist, the face and a future model read comes off one
 * [JarvisContext] — and the model boundary carries no raw phone data (§22, §26).
 */
class SurfacesTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 6, 14, 30, 0, 0, zone) // a Tuesday
    private val slot = CachedSlot("s", "c", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", "Africa/Nairobi")

    private fun nextClass(at: ZonedDateTime = now) =
        ScheduleEngine.current(listOf(slot), at, "HOSTEL", at.toInstant().toEpochMilli(), emptyList(), departurePlaceOf = { "HOSTEL" })!!

    @Test
    fun `the face shows the next class and when to leave`() {
        val face = WatchFace.model(Fixtures.context(now, battery = BatteryReading(0, 64, false), nextClass = nextClass(), wake = LocalTime.of(6, 30), bedtime = LocalTime.of(22, 30)))
        assertEquals("JARVIS · TUE 06", face.kicker)
        assertEquals("COSC 464", face.nextTitle)
        assertEquals("16:00 · SRP B01A", face.nextDetail)
        assertEquals("LEAVE 15:40", face.leave)
        assertEquals("PHONE 64%", face.status)
        assertFalse(face.alert)
        assertEquals(0.5, face.dayProgress, 0.01) // 06:30 → 22:30, and it is 14:30
    }

    @Test
    fun `a live alert and a dying phone take over the face`() {
        val iv = InterventionEngine.forClass(nextClass(now.withHour(15).withMinute(41)), "HOSTEL", now.withHour(15).withMinute(41))!!
        val face = WatchFace.model(Fixtures.context(now.withHour(15).withMinute(41), battery = BatteryReading(0, 14, false), nextClass = nextClass(now.withHour(15).withMinute(41)), interventions = listOf(iv)))
        assertEquals("Time to leave", face.nextTitle)
        assertEquals("PHONE 14% · CHARGE", face.status)
        assertTrue(face.alert)
    }

    @Test
    fun `an empty day says so`() {
        val face = WatchFace.model(Fixtures.context(now))
        assertEquals("Nothing planned", face.nextTitle)
        assertNull(face.leave)
        assertEquals("PHONE —", face.status)
    }

    @Test
    fun `the wrist's status line carries a dying phone`() {
        val (_, artist) = WatchLine.status(Fixtures.context(now, battery = BatteryReading(0, 12, false), slots = listOf(slot), nextClass = nextClass()))
        assertTrue(artist, artist.contains("phone 12%"))
        assertTrue(artist.length <= 40)
    }

    @Test
    fun `the model boundary keeps observed, inferred and predicted apart, and no raw data`() {
        val ctx =
            Fixtures.context(
                now, place = "HOSTEL", wifi = "Mbuya-Home-5G", fix = Sensors.Fix(-0.3318, 37.6469, 12, 0, "fused"),
                battery = BatteryReading(0, 64, false), nextClass = nextClass(),
                nextPlace = Predictor.PlacePrediction("CAMPUS", 0.8, 6, listOf("6 of 7 from hostel")),
                sessions = listOf(Session(SessionKind.SLEEP, now.minusHours(15).toInstant().toEpochMilli(), now.minusHours(8).toInstant().toEpochMilli(), 0.85, Provenance.OBSERVED, listOf("the watch recorded 7 h"))),
            )
        val json = ctx.toJson().toString()
        assertFalse("no Wi-Fi name", json.contains("Mbuya-Home-5G"))
        assertFalse("no coordinates", json.contains("37.6469") || json.contains("-0.3318"))
        val o = ctx.toJson()
        assertTrue("assessment" in o && "predicted" in o && "sessions" in o)
        assertTrue(json.contains("\"basis\":\"PREDICTED\""))
        assertTrue(json.contains("\"attention\""))
    }
}
