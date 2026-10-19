package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.ReminderEventEntity
import com.jarvis.app.sensors.LocalJarvis
import com.jarvis.app.sensors.PlanInputs
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.sensors.RoutineSeeds
import com.jarvis.app.sensors.Situation
import com.jarvis.app.sensors.WeeklyBlock
import com.jarvis.app.sensors.Workout
import com.jarvis.app.ui.Headlines
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The night of 30 Sep → 1 Oct 2026, replayed. At 23:58 the home led with "Gym — Legs + Core,
 * tomorrow 06:00" in a "SLEEP WINDOW", and at 23:57 a full-screen card said "Bedtime was 22:10 —
 * 107 min ago. Phone down." — a bedtime worked back from a 05:40 wake that only a gym he had
 * stopped going to set, while his own "Wake up" alarm at 08:00 sat unread.
 *
 * Brian: "Next up should be sleep then wake up … I'm not going to the gym anytime soon … minimal
 * six hours based on my schedule, but it's not fixed."
 */
class TonightSimulationTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val wednesday = LocalDate.of(2026, 9, 30)
    private val thursday = LocalDate.of(2026, 10, 1)
    private val friday = LocalDate.of(2026, 10, 2)
    private val saturday = LocalDate.of(2026, 10, 3)

    private fun at(d: LocalDate, h: Int, m: Int): ZonedDateTime = d.atTime(h, m).atZone(zone)

    private fun slot(code: String, weekday: Int, start: String, end: String, venue: String) =
        CachedSlot("$code-$weekday", "c-$code", code, code, weekday, start, end, venue, zone.id)

    private val slots =
        listOf(
            slot("COSC 434", 0, "13:00", "16:00", "SRP R403"),
            slot("COSC 472", 1, "07:00", "10:00", "BSR401"),
            slot("COSC 428", 2, "10:00", "13:00", "SRP B01C"),
            slot("COSC 435", 2, "13:00", "16:00", "BSL303"),
            slot("COSC 464", 2, "16:00", "19:00", "SRP B01A"),
            slot("COSC 451", 4, "07:00", "10:00", "BSL303"),
        )

    /** The routine on his phone that night: Jarvis's 2026-09-22 plan plus his edits (from the snapshot). */
    private val before =
        Routine(
            enabled = true,
            gymDays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
            gymCycle = listOf(Workout("Push", listOf("Bench press")), Workout("Pull", listOf("Lat pulldown")), Workout("Legs + Core", listOf("Squat"))),
            gymStart = LocalTime.of(6, 0),
            gymMinutes = 60,
            wakeTarget = LocalTime.of(6, 30),
            breakfastAfterWakeMinutes = 45,
            supperPrep = LocalTime.of(19, 0),
            revisionMinutes = 120,
            windDown = LocalTime.of(21, 30),
            bedtimeLatest = LocalTime.of(0, 50),
            sleepHours = 7.5,
            weekly =
                listOf(
                    WeeklyBlock("Church", DayOfWeek.SUNDAY, LocalTime.of(10, 0), LocalTime.of(13, 0), "CHURCH"),
                    WeeklyBlock("Rotaract", DayOfWeek.WEDNESDAY, LocalTime.of(19, 0), LocalTime.of(21, 0), null),
                ),
        )

    /** What he said, applied once. */
    private val after = RoutineSeeds.stated20261001(before)!!

    private fun reminder(title: String, fire: ZonedDateTime) =
        ReminderEventEntity(
            id = "local:$title-$fire", alarmId = title.hashCode(), kind = "reminder", channel = "reminders",
            fireAt = fire.toInstant().toEpochMilli(), title = title, body = "Reminder", exact = true, deepLink = "jarvis://today",
        )

    /** The alarm he set himself for Thursday. */
    private val wakeUp = reminder("Wake up", at(thursday, 8, 0))
    private val alarms get() = RoutinePlanner.wakeAlarms(listOf(wakeUp), zone)

    private fun situation(now: ZonedDateTime, wake: LocalTime, screenOn: Boolean, firm: Boolean = true, lastTouchHoursAgo: Long = 0) =
        Situation(
            now = now, battery = null, drainPctPerHour = null, drainHistory = emptyList(), knownSockets = emptyList(),
            place = "HOME", screenOn = screenOn, screenOnMinutes = null, slots = slots, money = null,
            routine = after, bedtime = LocalTime.of(2, 0), wake = wake, wakeFirm = firm,
            lastInteractiveAt = now.minusHours(lastTouchHoursAgo).toInstant().toEpochMilli(),
        )

    @Test
    fun `what he said turns the gym off and hands sleep to the schedule`() {
        assertTrue(after.gymDays.isEmpty())
        assertEquals("the workouts wait for when he goes back", before.gymCycle, after.gymCycle)
        assertEquals(6.0, after.sleepHours!!, 0.0)
        assertNull(after.wakeTarget)
        assertNull(after.bedtimeLatest)
        assertNull(after.windDown)
        assertEquals("it survives the store", after, Routine.fromJson(after.toJson()))
        assertNull("applied once: nothing left to change", RoutineSeeds.stated20261001(after))
        assertTrue("no gym planned any day", (0L..6L).none { d -> RoutinePlanner.day(after, slots, wednesday.plusDays(d), zone).any { it.key == "gym" } })
    }

    @Test
    fun `his own alarm is the wake and the night is planned back from it`() {
        val nap = reminder("Wake up", at(thursday, 14, 0))
        val onlineClass = reminder("Online class", at(thursday, 8, 0))
        assertEquals("a morning 'Wake up' only — not a nap, not another reminder", mapOf(thursday to LocalTime.of(8, 0)), RoutinePlanner.wakeAlarms(listOf(wakeUp, nap, onlineClass), zone))
        assertEquals(LocalTime.of(8, 0), RoutinePlanner.wakeTime(after, slots, thursday, zone, alarms[thursday]))
        assertEquals("seven hours before 08:00", LocalTime.of(1, 0), RoutinePlanner.bedtime(after, slots, wednesday, zone, alarms))
        assertEquals("wind-down an hour before", LocalTime.of(1, 0), RoutinePlanner.windDown(after, LocalTime.of(2, 0)))
        // Even the old routine now takes his alarm over the gym's 05:40 — before, the alarm was never read.
        assertEquals(LocalTime.of(8, 0), RoutinePlanner.wakeTime(before, slots, thursday, zone, alarms[thursday]))
    }

    @Test
    fun `at 23 58 next up is sleep, then wake up, and no gym`() {
        val now = at(wednesday, 23, 58)
        val up = Headlines.upcoming(slots, listOf(wakeUp), emptyList(), now, after, "HOME", plan = PlanInputs(alarms = alarms))
        assertTrue(up.none { it.title.startsWith("Gym") })
        val card = Headlines.nextUp(up, now, "HOME")
        assertEquals("Sleep", card.title)
        assertEquals("tonight 01:00", card.whenText)
        val then = up.first { it.start.isAfter(at(thursday, 2, 0)) }
        assertEquals("Wake up", then.title)
        assertEquals(LocalTime.of(8, 0), then.start.toLocalTime())
    }

    @Test
    fun `at 03 00 he is in it - now sleep until 08 00`() {
        val now = at(thursday, 3, 0)
        val up = Headlines.upcoming(slots, listOf(wakeUp), emptyList(), now, after, "HOME", plan = PlanInputs(alarms = alarms))
        val card = Headlines.nextUp(up, now, "HOME")
        assertEquals("NOW", card.label)
        assertEquals("Sleep", card.title)
        assertTrue(card.whenText, card.whenText.contains("08:00"))
    }

    @Test
    fun `nothing nags at 23 57, and past 02 00 with the screen lit it does`() {
        assertTrue(LocalJarvis.propose(situation(at(wednesday, 23, 57), LocalTime.of(8, 45), screenOn = true)).none { it.action == "SLEEP_NOW" })
        assertTrue(LocalJarvis.propose(situation(at(thursday, 2, 20), LocalTime.of(8, 0), screenOn = true)).any { it.action == "SLEEP_NOW" })
    }

    /**
     * 04:03, inside the night his 08:00 alarm ends: the bedtime is that night's 02:00 — not tonight's 23:45
     * (Friday's 07:00 class) read back as "Bedtime was 23:45 — 258 min ago", as the phone said it.
     */
    @Test
    fun `at 04 03 the night is still last night's`() {
        val now = at(thursday, 4, 3)
        val wake = RoutinePlanner.wakeTime(after, slots, thursday, zone, alarms[thursday])
        val night = RoutinePlanner.nightOf(now.toLocalDateTime(), wake)
        assertEquals(wednesday, night)
        assertEquals(LocalTime.of(1, 0), RoutinePlanner.bedtime(after, slots, night, zone, alarms))
        assertEquals("up at 08:00: from then on the night is tonight's", thursday, RoutinePlanner.nightOf(at(thursday, 8, 0).toLocalDateTime(), wake))
        assertEquals("no wake known: 04:00 divides them", thursday, RoutinePlanner.nightOf(now.toLocalDateTime(), null))
        assertEquals(wednesday, RoutinePlanner.nightOf(at(thursday, 3, 59).toLocalDateTime(), null))
        val said = LocalJarvis.propose(situation(now, LocalTime.of(8, 0), screenOn = true)).single { it.action == "SLEEP_NOW" }
        assertTrue(said.reasons.first(), said.reasons.first().startsWith("Bedtime was 02:00 — 123 min ago."))
    }

    @Test
    fun `a screen gone dark is a phone put down - no sleep nag`() {
        val now = at(thursday, 2, 50)
        // Dark two minutes: the old rule still counted it lit for five.
        val dark = situation(now, LocalTime.of(8, 0), screenOn = false).copy(lastInteractiveAt = now.minusMinutes(2).toInstant().toEpochMilli())
        assertTrue(LocalJarvis.propose(dark).none { it.action == "SLEEP_NOW" })
    }

    @Test
    fun `a free morning never nags him awake, a class morning does`() {
        assertFalse("Saturday: no alarm, no class", RoutinePlanner.wakeFirm(after, slots, saturday, zone))
        assertTrue("Friday: COSC 451 at 07:00", RoutinePlanner.wakeFirm(after, slots, friday, zone))
        assertTrue(LocalJarvis.propose(situation(at(saturday, 9, 0), LocalTime.of(8, 30), screenOn = false, firm = false, lastTouchHoursAgo = 6)).none { it.action == "WAKE_UP" })
        assertTrue(LocalJarvis.propose(situation(at(friday, 6, 10), LocalTime.of(5, 45), screenOn = false, firm = true, lastTouchHoursAgo = 6)).any { it.action == "WAKE_UP" })
    }

    @Test
    fun `wind-down is the hour before bedtime and never lasts all afternoon`() {
        fun state(now: ZonedDateTime, wake: LocalTime) =
            Fixtures.context(now, place = "HOME", wake = wake, bedtime = LocalTime.of(2, 0)).copy(routine = after).state
        assertEquals(RoutineState.AT_HOME, state(at(wednesday, 15, 0), LocalTime.of(8, 45)))
        assertEquals("after supper, before a late bedtime — not 'SLEEP WINDOW'", RoutineState.RESTING, state(at(wednesday, 23, 58), LocalTime.of(8, 45)))
        assertEquals(RoutineState.WINDING_DOWN, state(at(thursday, 1, 30), LocalTime.of(8, 0)))
        assertEquals(RoutineState.SLEEP_WINDOW, state(at(thursday, 3, 0), LocalTime.of(8, 0)))
    }

    @Test
    fun `a class night still guards six hours`() {
        assertEquals(LocalTime.of(5, 45), RoutinePlanner.wakeTime(after, slots, friday, zone))
        assertEquals(LocalTime.of(22, 45), RoutinePlanner.bedtime(after, slots, thursday, zone, alarms))
    }

    @Test
    fun `a free day follows his real mornings`() {
        val now = at(thursday, 12, 0)
        val mornings = (1..10).map { d -> at(thursday.minusDays(d.toLong()), 8, 10).toInstant().toEpochMilli() to true }
        val usual = RhythmAnalytics.usualWake(mornings, now)
        assertEquals(LocalTime.of(8, 10), usual)
        assertEquals("Friday night → a free Saturday: seven hours before his real 08:10", LocalTime.of(1, 10), RoutinePlanner.bedtime(after, slots, friday, zone, emptyMap(), usual))
    }
}
