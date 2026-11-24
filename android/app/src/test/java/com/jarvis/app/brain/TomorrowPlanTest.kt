package com.jarvis.app.brain

import com.jarvis.app.data.local.ScheduleChangeRow
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TomorrowPlanTest {
    private val wed = LocalDate.of(2026, 11, 25)
    private val zone = ZoneId.of("Africa/Nairobi")

    /** 2026-11-24: "COSC 428 Kesho 8am. Get ready to present" + the task "COSC 428 — group presentation". */
    @Test fun aClassWhereWorkIsHandedInEndsThatWork() {
        val moved = ScheduleChangeRow(unit = "COSC 428", kind = "MOVED", date = wed.toString(), time = "08:00", venue = null, source = "EB1/CS/23", excerpt = "COSC 428 Kesho 8am.", confidence = 0.8, status = ScheduleChangeRow.ACCEPTED, createdAt = 0, decidedAt = 0)
        assertEquals(setOf("COSC 428"), TomorrowPlan.delivered(listOf(moved), listOf("COSC 428 — group presentation"), wed))
        assertTrue(TomorrowPlan.delivered(listOf(moved), listOf("COSC 428 — assignment"), wed).isEmpty())
    }

    @Test fun gymAndTimeOutGoInTheGaps() {
        fun at(h: Int) = wed.atTime(h, 0).atZone(zone)
        val classes = listOf(
            DayPlan.Entry(id = "c1", kind = DayPlan.Kind.CLASS, title = "COSC 428", start = at(8), end = at(11)),
            DayPlan.Entry(id = "c2", kind = DayPlan.Kind.CLASS, title = "COSC 464", start = at(16), end = at(19)),
        )
        val out = TomorrowPlan.fill(classes, at(7), at(22))
        val gym = out.first { it.title == "Gym" }
        assertEquals(at(19), gym.start)
        val outT = out.first { it.title.startsWith("Time out") }
        assertEquals(at(20), outT.start)
    }
}
