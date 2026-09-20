package com.jarvis.app.sensors

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.DecisionRow
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The routine, laid out around the real week, and the nags it earns. */
class RoutineTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val routine = Routine()

    private fun slot(weekday: Int, start: String, end: String, code: String) =
        CachedSlot("$code-$weekday", code, code, code, weekday, start, end, "R", "Africa/Nairobi")

    // The verified week: Mon 13–16, Tue 07–10, Wed 10–13 / 13–16 / 16–19, Fri 07–10.
    private val week =
        listOf(
            slot(0, "13:00", "16:00", "COSC 434"),
            slot(1, "07:00", "10:00", "COSC 472"),
            slot(2, "10:00", "13:00", "COSC 428"),
            slot(2, "13:00", "16:00", "COSC 435"),
            slot(2, "16:00", "19:00", "COSC 464"),
            slot(4, "07:00", "10:00", "COSC 451"),
        )
    private val monday = LocalDate.of(2026, 9, 21)

    private fun items(day: LocalDate) = RoutinePlanner.day(routine, week, day, nairobi).associateBy { it.key }

    @Test
    fun `a free morning keeps the early gym and breakfast after it`() {
        val mon = items(monday)
        assertEquals(LocalTime.of(6, 0), mon.getValue("gym").start.toLocalTime())
        assertEquals(LocalTime.of(7, 10), mon.getValue("breakfast").start.toLocalTime())
        assertEquals(LocalTime.of(5, 40), RoutinePlanner.wakeTime(routine, week, monday, nairobi))
    }

    @Test
    fun `a seven o'clock class moves the gym after it and wakes him early`() {
        val tue = items(monday.plusDays(1))
        assertEquals(LocalTime.of(10, 15), tue.getValue("gym").start.toLocalTime())
        assertEquals(LocalTime.of(5, 45), RoutinePlanner.wakeTime(routine, week, monday.plusDays(1), nairobi))
        // breakfast before the class, not at wake + 45 (06:30) which would collide
        assertEquals(LocalTime.of(6, 30), tue.getValue("breakfast").start.toLocalTime())
    }

    @Test
    fun `wednesday's late class pushes supper and leaves no gym window`() {
        val wed = items(monday.plusDays(2))
        assertEquals(LocalTime.of(19, 15), wed.getValue("supper").start.toLocalTime())
        assertEquals(LocalTime.of(6, 0), wed.getValue("gym").start.toLocalTime()) // 10:00 class is 3 h away: early gym stands
    }

    @Test
    fun `revision takes the longest free window`() {
        val mon = items(monday)
        val rev = mon.getValue("revision")
        // Monday: class 13–16; the morning after breakfast is the longest window, capped at two hours.
        assertEquals(LocalTime.of(9, 0), rev.start.toLocalTime())
        assertEquals(LocalTime.of(11, 0), rev.end!!.toLocalTime())
    }

    @Test
    fun `bedtime comes forward when tomorrow starts early`() {
        // Monday night: Tuesday wakes at 05:45 → 7.5 h → 22:15.
        assertEquals(LocalTime.of(22, 15), RoutinePlanner.bedtime(routine, week, monday, nairobi))
        // Saturday night: Sunday has nothing → the latest, 23:00.
        assertEquals(LocalTime.of(23, 0), RoutinePlanner.bedtime(routine, week, monday.plusDays(5), nairobi))
    }

    @Test
    fun `the seed file's shape is read and anything missing keeps the default`() {
        val r = Routine.fromJson("""{"morning":{"wake_target":"06:45"},"night":{"wind_down_start":"21:00","bedtime":"adaptive"},"gym":{"days":["MON","WED"]}}""")
        assertEquals(LocalTime.of(6, 45), r.wakeTarget)
        assertEquals(LocalTime.of(21, 0), r.windDown)
        assertEquals(LocalTime.of(23, 0), r.bedtimeLatest) // "adaptive" is not a clock
        assertEquals(2, r.gymDays.size)
        assertEquals(Routine(), Routine.fromJson("not json"))
    }

    // --- the nags ------------------------------------------------------------------------

    private fun situation(now: ZonedDateTime, screenOn: Boolean?, battery: BatteryReading? = null, lastTouch: Long? = null, nags: Boolean = true) =
        Situation(
            now = now, battery = battery, drainPctPerHour = null, drainHistory = emptyList(), knownSockets = emptyList(),
            place = null, screenOn = screenOn, screenOnMinutes = null, slots = week, money = null,
            routine = routine,
            bedtime = RoutinePlanner.bedtime(routine, week, if (now.toLocalTime() < LocalTime.of(4, 0)) now.toLocalDate().minusDays(1) else now.toLocalDate(), nairobi),
            wake = RoutinePlanner.wakeTime(routine, week, now.toLocalDate(), nairobi),
            lastInteractiveAt = lastTouch, nagsEnabled = nags,
        )

    private fun spoke(action: String, at: ZonedDateTime) =
        DecisionRow(id = "$action-${at.toEpochSecond()}", at = at.toInstant().toEpochMilli(), action = action, reasons = "", spoke = true, suppressedBy = null, urgent = false, response = null, synced = true)

    @Test
    fun `past bedtime with the screen lit is nagged every fifteen minutes through quiet hours`() {
        val late = monday.atTime(22, 50).atZone(nairobi) // Monday's bedtime is 22:15
        val first = LocalJarvis.decide(situation(late, screenOn = true), emptyList())
        assertEquals("SLEEP_NOW", first.action)
        assertTrue(first.reasons[0], first.reasons[0].startsWith("Bedtime was 22:15 — 35 min ago. Phone down."))
        // ten minutes on: held by its own interval
        val soon = LocalJarvis.decide(situation(late.plusMinutes(10), screenOn = true), listOf(spoke("SLEEP_NOW", late)))
        assertEquals("repeat_cooldown", soon.suppressedBy)
        // sixteen minutes on, still lit: again, and urgent by now
        val again = LocalJarvis.decide(situation(late.plusMinutes(16), screenOn = true), listOf(spoke("SLEEP_NOW", late)))
        assertEquals("SLEEP_NOW", again.action)
        assertTrue(again.urgent)
        // screen dark: silence
        assertEquals("DO_NOTHING", LocalJarvis.decide(situation(late.plusMinutes(16), screenOn = false), listOf(spoke("SLEEP_NOW", late))).action)
    }

    @Test
    fun `the sleep nag mentions the charger when the phone is off it`() {
        val late = monday.atTime(22, 20).atZone(nairobi)
        val d = LocalJarvis.decide(situation(late, screenOn = true, battery = BatteryReading(late.toInstant().toEpochMilli(), 40, false)), emptyList())
        assertTrue(d.reasons[0], d.reasons[0].endsWith("Put it on the charger."))
    }

    @Test
    fun `untouched past the wake time rings`() {
        val morning = monday.plusDays(1).atTime(6, 10).atZone(nairobi) // Tuesday wakes at 05:45
        val lastTouch = monday.atTime(22, 30).atZone(nairobi).toInstant().toEpochMilli()
        val d = LocalJarvis.decide(situation(morning, screenOn = false, lastTouch = lastTouch), emptyList())
        assertEquals("WAKE_UP", d.action)
        assertTrue(d.urgent)
        // touched at 05:50: he is up
        val up = LocalJarvis.decide(situation(morning, screenOn = false, lastTouch = morning.minusMinutes(20).toInstant().toEpochMilli()), emptyList())
        assertEquals("DO_NOTHING", up.action)
    }

    @Test
    fun `a low battery nags every half hour until it charges`() {
        val noon = monday.atTime(12, 0).atZone(nairobi)
        val low = BatteryReading(noon.toInstant().toEpochMilli(), 15, false)
        val first = LocalJarvis.decide(situation(noon, screenOn = true, battery = low), emptyList())
        assertEquals("CHARGE_NOW", first.action)
        val held = LocalJarvis.decide(situation(noon.plusMinutes(20), screenOn = true, battery = low), listOf(spoke("CHARGE_NOW", noon)))
        assertEquals("repeat_cooldown", held.suppressedBy)
        val again = LocalJarvis.decide(situation(noon.plusMinutes(31), screenOn = true, battery = low), listOf(spoke("CHARGE_NOW", noon)))
        assertEquals("CHARGE_NOW", again.action)
        val charging = LocalJarvis.decide(situation(noon.plusMinutes(31), screenOn = true, battery = low.copy(charging = true)), listOf(spoke("CHARGE_NOW", noon)))
        assertEquals("DO_NOTHING", charging.action)
    }

    @Test
    fun `nags off means the polite rules only`() {
        val late = monday.atTime(22, 50).atZone(nairobi)
        assertEquals("DO_NOTHING", LocalJarvis.decide(situation(late, screenOn = true, nags = false), emptyList()).action)
    }

    @Test
    fun `the next exact check is the moment that matters`() {
        val evening = monday.atTime(20, 0).atZone(nairobi)
        val s = situation(evening, screenOn = true)
        val next = RoutineAlarms.next(s, Decision("x", LocalJarvis.DO_NOTHING, emptyList(), "no_candidates", false))
        assertEquals(LocalTime.of(21, 30), next!!.toLocalTime()) // wind-down first
        val nag = RoutineAlarms.next(s.copy(now = monday.atTime(22, 30).atZone(nairobi)), Decision("y", "SLEEP_NOW", emptyList(), null, false))
        assertEquals(LocalTime.of(22, 45), nag!!.toLocalTime())
        assertNull(RoutineAlarms.next(s.copy(routine = routine, bedtime = null, wake = null), Decision("z", LocalJarvis.DO_NOTHING, emptyList(), "no_candidates", false))?.takeIf { it.toLocalTime() != LocalTime.of(21, 30) })
    }
}
