package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The feature check, 2026-10-27 (#9, #17), on his own stored routine as the phone held it that night. */
class FeatureCheckPlanTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    private val routine =
        Routine.fromJson(
            """{"gym":{"days":["MON","TUE","WED","THU","FRI","SAT"],"start":"06:00","minutes":"60","split":{},"cycle":[]},""" +
                """"morning":{"wake_target":"06:30"},"meals":{"breakfast":{"after_wake_minutes":"45"},"supper":{"prep_start":"19:00"}},""" +
                """"revision":{"minutes":"120"},"night":{"wind_down_start":"21:30","bedtime":"23:00","sleep_hours":"7.5"}}""",
        )

    private val wednesday = LocalDate.of(2026, 10, 28)
    private val slots = listOf(CachedSlot("s", "c", "COSC 428", "OS", 2, "10:00", "13:00", "SRP B01C", "Africa/Nairobi"))

    @Test
    fun `breakfast never sits inside the gym block`() {
        val items = RoutinePlanner.day(routine, slots, wednesday, zone, today = wednesday)
        val gym = items.firstOrNull { it.key == "gym" }
        val breakfast = items.firstOrNull { it.key == "breakfast" }
        assertNotNull("a gym block today", gym)
        assertNotNull("a breakfast today", breakfast)
        val inside = !breakfast!!.start.isBefore(gym!!.start) && breakfast.start.isBefore(gym.end ?: gym.start.plusMinutes(60))
        assertFalse("breakfast ${breakfast.start.toLocalTime()} inside gym ${gym.start.toLocalTime()}–${gym.end?.toLocalTime()}", inside)
    }

    @Test
    fun `a CAT with only a date is a deadline, not a 09 00 sitting`() {
        val due = wednesday.atTime(RoutinePlanner.UNTIMED)
        val items = RoutinePlanner.day(routine, slots, wednesday, zone, focus = "COSC 428 CAT", today = wednesday, assessments = listOf(due to "COSC 428 CAT"))
        assertTrue("nothing is said to be before a 23:59 test", items.none { it.note?.contains("before the 23:59 test") == true })
        val revision = items.firstOrNull { it.key == "revision" }
        // With a timed test the 09:00–11:00 sitting was busy; untimed, nothing blocks the morning for it.
        assertTrue("revision is still planned for the CAT", revision != null)
    }
}
