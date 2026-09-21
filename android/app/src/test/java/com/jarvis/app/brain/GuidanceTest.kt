package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.BatteryReading
import com.jarvis.app.sensors.Budgets
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import com.jarvis.app.watch.WatchState
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the data says, in words that name the facts behind them. */
class GuidanceTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val monday = ZonedDateTime.of(2026, 9, 21, 21, 49, 0, 0, nairobi)
    private val slots =
        listOf(
            CachedSlot("m", "c", "COSC 434", "DS", 0, "13:00", "16:00", "SRP R403", "Africa/Nairobi"),
            CachedSlot("t", "c", "COSC 472", "IS", 1, "07:00", "10:00", "BSR401", "Africa/Nairobi"),
        )

    private fun ctx(now: ZonedDateTime = monday, battery: BatteryReading? = BatteryReading(now.toInstant().toEpochMilli(), 19, false), place: String? = "HOME"): JarvisContext {
        val routine = Routine()
        val night = if (now.toLocalTime() < LocalTime.of(4, 0)) now.toLocalDate().minusDays(1) else now.toLocalDate()
        return JarvisContext(
            now = now,
            place = place,
            placeAt = now.toInstant().toEpochMilli(),
            wifi = null,
            fix = null,
            battery = battery,
            drainPctPerHour = null,
            drainHistory = emptyList(),
            knownSockets = emptyList(),
            screenOn = true,
            screenOnMinutes = 10,
            lastInteractiveAt = now.toInstant().toEpochMilli(),
            slots = slots,
            deadlines = emptyList(),
            reminders = emptyList(),
            tasks = emptyList(),
            routine = routine,
            wake = RoutinePlanner.wakeTime(routine, slots, now.toLocalDate(), nairobi),
            bedtime = RoutinePlanner.bedtime(routine, slots, night, nairobi),
            routineToday = RoutinePlanner.day(routine, slots, now.toLocalDate(), nairobi),
            workout = routine.gymSplit[now.dayOfWeek],
            gymTicks = emptySet(),
            gymSkips = emptySet(),
            gymSession = null,
            money = null,
            budgets = Budgets(),
            travelHistory = emptyList(),
            nextClass = ScheduleEngine.current(slots, now, place, now.toInstant().toEpochMilli(), emptyList()),
            interventions = emptyList(),
            watch = WatchState(),
            nagsEnabled = true,
        )
    }

    @Test
    fun `sleep says why the wake time is what it is, how much sleep that is, and about the phone`() {
        // Tuesday starts with COSC 472 at 07:00: up 05:45, in bed by 22:15 for 7.5 h.
        assertEquals(
            "Up at 05:45 for COSC 472 at 07:00 — 7.5 h if you're asleep by 22:15. Phone at 19% — charge it tonight.",
            Guidance.forRoutine(ctx(), "sleep"),
        )
        // On the charger, nothing to say about the phone.
        assertEquals(
            "Phone down. Sleep by 22:15 — up at 05:45 for COSC 472 at 07:00.",
            Guidance.forRoutine(ctx(battery = BatteryReading(monday.toInstant().toEpochMilli(), 40, true)), "wind_down"),
        )
    }

    @Test
    fun `the day line is the plan until something happens, then the tally`() {
        val morning = monday.withHour(6).withMinute(30)
        assertEquals("Today: COSC 434 at 13:00 · gym at 06:00 · revision at 09:00.", Guidance.dayLine(ctx(morning), emptyList(), emptyList()))
        val dayStart = monday.toLocalDate().atStartOfDay(nairobi).toInstant().toEpochMilli()
        val events =
            listOf(
                EventRow(at = dayStart + 13 * 3_600_000L, type = EventType.CLASS_STATE, refId = "class:COSC 434:2026-09-21", context = null, outcome = "completed"),
                EventRow(at = dayStart + 7 * 3_600_000L, type = EventType.GYM_COMPLETED, refId = "2026-09-21", context = EventLog.json(mapOf("minutes" to 52)), outcome = "completed"),
            )
        assertEquals("Today: 1 of 1 classes made · gym done (52 min).", Guidance.dayLine(ctx(), events, emptyList()))
    }
}
