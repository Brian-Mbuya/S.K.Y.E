package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutinePlanner
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Invariant #1 (Phase 20): a flexible block the planner places — revision,
 * a chore, the gym — never overlaps a fixed class. Classes constrain the plan;
 * they are not just another row on the timeline.
 */
class RoutineConstraintTest {
    private val zone = ZoneId.of("Africa/Nairobi")

    // Tuesday classes: 07:00-10:00 and 13:00-16:00 (weekday 1).
    private val slots =
        listOf(
            CachedSlot("s1", "c1", "COSC 472", "Networks", 1, "07:00", "10:00", "LH1", "Africa/Nairobi"),
            CachedSlot("s2", "c2", "COSC 435", "OS", 1, "13:00", "16:00", "LH2", "Africa/Nairobi"),
        )

    @Test
    fun `no flexible block the planner places overlaps a class`() {
        val tuesday = LocalDate.of(2026, 9, 22)
        val items =
            RoutinePlanner.day(
                Routine.jarvisPlan(), slots, tuesday, zone,
                focus = "COSC 435 (CAT in 3 days)", choreDoneOn = emptyMap(), gymDoneDates = emptySet(), today = tuesday,
            )
        val classes = slots.filter { it.weekday == 1 }.map {
            tuesday.atTime(java.time.LocalTime.parse(it.startTime)).atZone(zone) to tuesday.atTime(java.time.LocalTime.parse(it.endTime)).atZone(zone)
        }
        val flexible = items.filter { it.key == "revision" || it.key == "gym" || it.key.startsWith("chore:") }
        assertTrue("the planner produced a flexible block to check", flexible.isNotEmpty())
        for (item in flexible) {
            val end = item.end ?: item.start
            for ((cs, ce) in classes) {
                val overlaps = item.start.isBefore(ce) && end.isAfter(cs)
                assertTrue("${item.key} (${item.start.toLocalTime()}-${end.toLocalTime()}) overlaps class ${cs.toLocalTime()}-${ce.toLocalTime()}", !overlaps)
            }
        }
    }
}
