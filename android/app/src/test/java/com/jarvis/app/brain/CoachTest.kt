package com.jarvis.app.brain

import com.jarvis.app.sensors.RoutineItem
import com.jarvis.app.sensors.SleepNight
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Brian, 2026-11-03: "shouldn't I be recommended to sleep early, go to the gym, eat better, more exercise … and finish the
 * previous stuff". His week as the phone saw it, fed to the coach.
 */
class CoachTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val tuesday = LocalDate.of(2026, 11, 3)
    private fun at(h: Int, m: Int) = ZonedDateTime.of(tuesday.atTime(h, m), zone)
    private fun block(key: String, h: Int, m: Int, eh: Int? = null) = RoutineItem(key, key, at(h, m), eh?.let { at(it, 0) }, null)
    private val weekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    private val lateNight = SleepNight(tuesday, LocalTime.of(3, 47), LocalTime.of(8, 31), 271)
    private val today = listOf(block("breakfast", 9, 15), block("gym", 17, 0, 18), block("supper", 19, 0), block("wind_down", 21, 30))

    private fun inputs(
        nights: List<SleepNight> = listOf(lateNight),
        gymDone: Set<LocalDate> = setOf(tuesday.minusDays(7)),
        steps: Int? = 2_140,
        carried: List<Pair<String, LocalDate>> = listOf("Edit video for publicity" to tuesday.minusDays(1)),
        now: ZonedDateTime = at(9, 0),
    ) = Coach.Inputs(now, nights, awake = true, gymDone = gymDone, gymDays = weekdays, today = today, stepsYesterday = steps, carried = carried)

    @Test
    fun `after a 03 47 night, a skipped week and a sitting day, he hears all of it - at most four lines`() {
        val tips = Coach.tips(inputs())
        assertEquals(tips.toString(), Coach.MAX, tips.size)
        assertTrue(tips[0], tips[0].startsWith("Sleep earlier") && tips[0].contains("03:47") && tips[0].contains("4h31") && tips[0].contains("21:30") && tips[0].contains("23:00"))
        assertTrue(tips[1], tips[1].startsWith("No gym since Tuesday") && tips[1].contains("17:00"))
        assertTrue(tips[2], tips[2].contains("Edit video for publicity (since Mon)"))
        assertTrue(tips[3], tips[3].contains("2,140 steps"))
    }

    @Test
    fun `a good night, the gym yesterday, steps fine and nothing open - nothing to say`() {
        val good = SleepNight(tuesday, LocalTime.of(22, 45), LocalTime.of(6, 45), 480)
        assertTrue(Coach.tips(inputs(nights = listOf(good), gymDone = setOf(tuesday.minusDays(1)), steps = 9_000, carried = emptyList())).isEmpty())
    }

    @Test
    fun `a task made today is not carried over`() {
        val tips = Coach.tips(inputs(carried = listOf("Buy bread" to tuesday), gymDone = setOf(tuesday.minusDays(1)), steps = 9_000))
        assertTrue(tips.toString(), tips.none { it.contains("Buy bread") })
    }

    @Test
    fun `still up at 03 00 - sleep now, with no clock in the words`() {
        val tips = Coach.tips(inputs(nights = emptyList(), now = at(3, 0), gymDone = setOf(tuesday.minusDays(1)), steps = null, carried = emptyList()))
        assertEquals(listOf("Still up past midnight: sleep now, and from tonight on be in bed by 23:00."), tips)
    }

    @Test
    fun `after a late night, food is said at the plan's times`() {
        val tips = Coach.tips(inputs(gymDone = setOf(tuesday.minusDays(1)), steps = 9_000, carried = emptyList()))
        assertTrue(tips.toString(), tips.any { it == "Eat properly: breakfast at 09:15 and supper at 19:00, a real meal, not snacks." })
    }
}
