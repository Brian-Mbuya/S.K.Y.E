package com.jarvis.app.brain

import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-09, Brian: "the steps on the watch and my phone are not that accurate but they are two
 * sensors, I may be with one and not the other … even sleep … notify if there's an anomaly".
 */
class BodySenseTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 10, 9)
    private fun at(h: Int, m: Int = 0, d: LocalDate = day) = d.atTime(h, m).atZone(zone)
    private fun ms(h: Int, m: Int = 0, d: LocalDate = day) = at(h, m, d).toInstant().toEpochMilli()

    @Test
    fun `each hour takes the counter that saw more - the watch off his wrist, the phone on the desk`() {
        val watch = IntArray(24).also { it[9] = 1_200; it[10] = 0; it[14] = 800 } // charging at 10
        val phone = IntArray(24).also { it[9] = 900; it[10] = 1_500; it[14] = 0 } // left on the desk at 14
        val s = BodySense.steps(watch, phone)!!
        assertEquals(1_200 + 1_500 + 800, s.total)
        assertEquals("watch 2,000 · phone 2,400", s.split)
        assertNull(BodySense.steps(null, null))
        assertEquals(2_000, BodySense.steps(watch, null)!!.total)
        // The watch's day without its hours (Health Connect): both named, the day at least what either counted.
        val both = BodySense.steps(null, phone, watchTotal = 3_100)!!
        assertEquals(3_100, both.total)
        assertEquals("watch 3,100 · phone 2,400", both.split)
        assertEquals("phone 2,400", BodySense.steps(null, phone)!!.split)
    }

    @Test
    fun `too much phone is said against his own usual, by what took it, in his exam season`() {
        // 2026-10-09: "actual stuff to nag about, use of phone too much".
        val usual = listOf(200, 210, 190, 230, 220)
        val n = BodySense.phoneTime(at(18), 330, usual, "Instagram" to 140, awake = true)!!
        assertEquals("Phone: 5h30 today", n.title)
        assertTrue(n.body, n.body.startsWith("2h00 over your usual 3h30. Most of it Instagram (2h20). CATs in 23 days."))
        assertTrue(n.pressing)
        // Under four hours, or near his usual, or at night, or without enough days: nothing.
        assertNull(BodySense.phoneTime(at(18), 230, listOf(100, 100, 100), null, awake = true))
        assertNull(BodySense.phoneTime(at(18), 290, usual, null, awake = true))
        assertNull(BodySense.phoneTime(at(23, 30), 400, usual, null, awake = true))
        assertNull(BodySense.phoneTime(at(18), 400, listOf(200, 200), null, awake = true))
        // Two hours further over: said again, under a new key.
        assertTrue(BodySense.phoneTime(at(20), 450, usual, null, awake = true)!!.key != n.key)
        assertEquals("CATs in 23 days", ExamSeason.line(day))
        assertEquals("CATs this month · finals in 10 days", ExamSeason.line(LocalDate.of(2026, 11, 21)))
        assertNull(ExamSeason.line(LocalDate.of(2026, 9, 20)))
    }

    @Test
    fun `a screen that never sleeps - the night is the stretch with no app opened`() {
        // 2026-10-09: his screen timeout is "never", so the screen went on at 20:00 and never off.
        val yesterday = day.minusDays(1)
        val screen = listOf(ms(20, 0, yesterday) to true)
        // In bed on the phone till 01:05 (an app every 20 minutes or less), a glance at 03:20, up at 07:40.
        val opens =
            listOf(ms(22, 10, yesterday), ms(23, 50, yesterday), ms(23, 55, yesterday), ms(0, 10), ms(0, 25), ms(0, 45), ms(1, 5), ms(3, 20), ms(7, 40), ms(7, 45), ms(8, 15))
        val n = BodySense.screenNight(BodySense.handMarks(screen, opens), day, zone, ms(9, 0))!!
        assertEquals(LocalTime.of(1, 6), n.bed)
        assertEquals(LocalTime.of(7, 40), n.wake)
        assertEquals(6 * 60 + 34 - 1, n.minutes)
        // The screen alone shows no night at all.
        assertNull(BodySense.screenNight(screen, day, zone, ms(9, 0)))
    }

    @Test
    fun `the phone's counter becomes steps by hour, through a reboot, past a glitch`() {
        val samples =
            listOf(
                ms(8, 0) to 10_000L,
                ms(9, 0) to 11_000L, // 1,000 between 8 and 9
                ms(9, 30) to 200L, // rebooted: 200 new steps
                ms(10, 0) to 900_200L, // impossible in half an hour: ignored
                ms(11, 0) to 900_800L, // 600 between 10 and 11
            )
        val h = BodySense.phoneHourly(samples, day, zone)!!
        assertEquals(1_000, h[8])
        assertEquals(200, h[9])
        assertEquals(600, h[10])
        assertEquals(1_800, h.sum())
    }

    @Test
    fun `the watch's night - light and deep count, awake does not, across midnight`() {
        // 23:40 light, 01:00 deep, 03:00 awake, 03:20 light, 05:30 up.
        val phases = listOf(1 to (23 * 60 + 40), 2 to 60, 0 to 180, 1 to 200, 0 to 330)
        val n = BodySense.watchNight(phases, day)!!
        assertEquals(LocalTime.of(23, 40), n.bed)
        assertEquals(LocalTime.of(5, 30), n.wake)
        assertEquals(80 + 120 + 130, n.minutes)
        assertNull("a nap of minutes is not a night", BodySense.watchNight(listOf(1 to 600, 0 to 620), day))
    }

    @Test
    fun `the phone's night is the long dark stretch, a glance at the clock not breaking it`() {
        val yesterday = day.minusDays(1)
        val marks =
            listOf(
                ms(21, 0, yesterday) to true,
                ms(0, 40) to false, // asleep
                ms(3, 10) to true, // a glance
                ms(3, 13) to false,
                ms(5, 45) to true, // up
                ms(6, 30) to false,
                ms(7, 0) to true,
            )
        val n = BodySense.screenNight(marks, day, zone, ms(9, 0))!!
        assertEquals(LocalTime.of(0, 40), n.bed)
        assertEquals(LocalTime.of(5, 45), n.wake)
        assertEquals(5 * 60 + 5 - 3, n.minutes)
        // Still dark now: the wake is not known yet.
        assertNull(BodySense.screenNight(marks.take(4), day, zone, ms(4, 0)))
    }

    @Test
    fun `the phone's night wins (his word, 2026-10-12), the watch only fills a gap`() {
        val phone = SleepNight(day, LocalTime.of(0, 40), LocalTime.of(5, 45), 300)
        val watch = SleepNight(day, LocalTime.of(0, 50), LocalTime.of(5, 40), 280)
        val older = SleepNight(day.minusDays(1), LocalTime.of(23, 0), LocalTime.of(6, 0), 420)
        assertEquals(listOf(older, phone), BodySense.nights(listOf(watch), emptyList(), listOf(older, phone)))
        // A date the phone missed: the watch's night stands.
        assertEquals(listOf(older, watch), BodySense.nights(listOf(watch), emptyList(), listOf(older)))
    }

    @Test
    fun `his watch replayed one night three times - none of them is a night`() {
        // Read off his phone, 2026-10-12: 22:10–00:01, 111 min, on 9, 10 and 11 October.
        val replay = (9..11).map { SleepNight(java.time.LocalDate.of(2026, 10, it), LocalTime.of(22, 10), LocalTime.of(0, 1), 111) }
        assertEquals(emptyList<SleepNight>(), BodySense.nights(replay, emptyList(), emptyList()))
        // A two-hour "night" is not one either.
        assertEquals(emptyList<SleepNight>(), BodySense.nights(listOf(SleepNight(day, LocalTime.of(22, 42), LocalTime.of(1, 33), 107)), emptyList(), emptyList()))
    }

    @Test
    fun `what is unusual is said - a short night, a racing pulse sitting, no steps, home all day`() {
        val morning = BodySense.Reading(at(8), awake = true, lastNight = SleepNight(day, LocalTime.of(2, 0), LocalTime.of(5, 10), 190), usualSleep = 400)
        val short = BodySense.anomalies(morning).single()
        assertEquals("Slept 3h10 — short night", short.title)
        assertTrue(short.body.startsWith("Your usual is 6h40."))

        val sitting = BodySense.Reading(at(14), awake = true, pulse = ms(13, 55) to 118, resting = 76, stepsThisHour = 40)
        assertEquals("Pulse 118 while sitting", BodySense.anomalies(sitting).single().title)
        // Walking up a hill is not an anomaly.
        assertTrue(BodySense.anomalies(sitting.copy(stepsThisHour = 1_400)).isEmpty())
        // On a bench at the gym, few steps and a racing pulse are the workout (2026-10-11, World).
        assertTrue(BodySense.anomalies(sitting.copy(exerting = true)).isEmpty())

        val idle = BodySense.Reading(at(16), awake = true, steps = 640, homeSince = ms(7, 30), rainNext3h = 10)
        val said = BodySense.anomalies(idle).map { it.key.substringBefore(':') }
        assertEquals(listOf("steps-low", "home-long"), said)
        // Asleep, nothing.
        assertTrue(BodySense.anomalies(idle.copy(awake = false)).isEmpty())
    }

    @Test
    fun `rain is said at the door - 9 minutes before leaving, not for an online thing`() {
        val now = at(17, 31)
        val rain = BodySense.rain(now, at(17, 40), "Movie Night", online = false, weatherNow = "drizzle", rainNext3h = 84)
        assertNotNull(rain)
        assertEquals("Raining — take an umbrella", rain!!.title)
        assertEquals("drizzle now · 84% in the next 3 h · leave 17:40 for Movie Night", rain.body)
        assertNull(BodySense.rain(now, at(17, 40), "Kickoff", online = true, weatherNow = "drizzle", rainNext3h = 84))
        assertNull("hours before is not at the door", BodySense.rain(at(15, 0), at(17, 40), "x", false, "drizzle", 84))
        assertNull("dry is dry", BodySense.rain(now, at(17, 40), "x", false, "partly cloudy", 20))
    }

    @Test
    fun `a watch quiet for two hours while he is up is said, asleep it is not`() {
        val now = at(15, 0)
        val off = BodySense.watchOff(now, connected = false, lastSeenAt = ms(12, 40), linkLostAt = null, awake = true)
        assertEquals("Watch off the phone for 2 h", off!!.title)
        assertNull(BodySense.watchOff(now, connected = true, lastSeenAt = ms(12, 40), linkLostAt = null, awake = true))
        assertNull(BodySense.watchOff(now, connected = false, lastSeenAt = ms(14, 0), linkLostAt = null, awake = true))
        assertNull(BodySense.watchOff(now, connected = false, lastSeenAt = ms(12, 40), linkLostAt = null, awake = false))
    }

    @Test
    fun `his sitting pulse is the middle of the still hours`() {
        val hourly = IntArray(24).also { it[17] = 2_000 }
        val pulse = listOf(600 to 70, 605 to 72, 610 to 74, 615 to 76, 620 to 78, 625 to 80, 17 * 60 to 130, 17 * 60 + 5 to 135)
        assertEquals(76, BodySense.resting(pulse, hourly))
    }

    @Test
    fun `the night starts now when he is still up inside it`() {
        val sleep = com.jarvis.app.sensors.RoutineItem("sleep", "Sleep", at(23, 45, day.minusDays(1)), at(5, 45), null, "6 h of sleep · up at 05:45 for COSC 451 at 07:00")
        val now = ZonedDateTime.of(2026, 10, 9, 0, 3, 0, 0, zone)
        val moved = com.jarvis.app.sensors.RoutinePlanner.sleepNow(listOf(sleep), now, awake = true).single()
        assertEquals(at(0, 3), moved.start)
        assertEquals("5 h 42 m left · up at 05:45", moved.note)
        assertEquals(sleep, com.jarvis.app.sensors.RoutinePlanner.sleepNow(listOf(sleep), now, awake = false).single())
    }
}
