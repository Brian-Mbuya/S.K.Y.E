package com.jarvis.app.brain

import com.jarvis.app.sensors.Routine
import com.jarvis.app.sensors.RoutineForm
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Brian, 2026-11-03: "how i live does it really work, cause i said gym closes at 7pm yet asked to go to the gym at 8". The
 * hours field kept only lines starting with a weekday ("Sat 9am-1pm"); "closes at 7pm" was dropped, and the offer fell back
 * to 06:00–20:00. What he writes is now read, and an offer always fits a session before closing.
 */
class GymHoursTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val tuesday = LocalDate.of(2026, 11, 3)

    @Test
    fun `the ways he writes gym hours are all read`() {
        val seven = LocalTime.of(19, 0)
        assertEquals(DayOfWeek.entries.toSet(), RoutineForm.parseGymOpen("gym closes at 7pm").keys)
        assertEquals(RoutineForm.UNSAID to seven, RoutineForm.parseGymOpen("closes 7")[DayOfWeek.MONDAY])
        assertEquals(LocalTime.of(6, 0) to seven, RoutineForm.parseGymOpen("Mon-Fri 6am-7pm")[DayOfWeek.WEDNESDAY])
        assertEquals(null, RoutineForm.parseGymOpen("Mon-Fri 6am-7pm")[DayOfWeek.SATURDAY])
        assertEquals(LocalTime.of(6, 0) to seven, RoutineForm.parseGymOpen("opens 6am, closes 7pm")[DayOfWeek.FRIDAY])
        // A named day beats the general line, wherever it is written.
        val both = RoutineForm.parseGymOpen("Sat 9am-1pm, daily 6am-7pm")
        assertEquals(LocalTime.of(9, 0) to LocalTime.of(13, 0), both[DayOfWeek.SATURDAY])
        assertEquals(LocalTime.of(6, 0) to seven, both[DayOfWeek.TUESDAY])
        // The old form still reads.
        assertEquals(mapOf(DayOfWeek.SATURDAY to (LocalTime.of(9, 0) to LocalTime.of(13, 0))), RoutineForm.parseGymOpen("Sat 9am-1pm"))
    }

    private fun offers(h: Int, m: Int = 0) =
        DayOptimizer.suggest(
            Fixtures.context(tuesday.atTime(h, m).atZone(zone), place = "HOME", wake = LocalTime.of(8, 20), bedtime = LocalTime.of(23, 0))
                .copy(routine = Routine(enabled = true, gymOpen = RoutineForm.parseGymOpen("gym closes at 7pm"))),
            extra = DayOptimizer.Inputs(lastGym = tuesday.minusDays(4)),
        ).filter { it.kind == "gym" }

    @Test
    fun `with the gym shut at 19-00 an hour's session is never offered from 18-00 on`() {
        for (h in 6..21) {
            for (o in offers(h)) {
                assertTrue("at $h:00 offered ${o.start.toLocalTime()}–${o.end.toLocalTime()}", o.start.toLocalTime() < LocalTime.of(18, 0) && o.end.toLocalTime() <= LocalTime.of(19, 0))
            }
        }
        assertTrue("evening: no gym at all", offers(18, 30).isEmpty() && offers(20).isEmpty())
    }
}
