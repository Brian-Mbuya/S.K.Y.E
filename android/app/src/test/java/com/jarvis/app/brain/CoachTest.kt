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
        // An old task is not a tip any more (2026-11-13: "who cares about those stuff").
        assertTrue(tips.toString(), tips.none { it.contains("carried over") })
        assertTrue(tips.toString(), tips.any { it.contains("2,140 steps") })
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
    fun `at 05-00 with no sleep and breakfast at 09-00 - sleep till the plan's wake, and the alarm for it`() {
        // Brian: "like its 5 and i have breakfast at 9, without any sleep".
        val plan = listOf(block("sleep", 5, 0, 8).copy(end = at(8, 30)), block("breakfast", 9, 0), block("revision", 10, 0, 12))
        val i = Coach.Inputs(at(5, 0), emptyList(), awake = true, gymDone = setOf(tuesday.minusDays(1)), gymDays = weekdays, today = plan, stepsYesterday = null, carried = emptyList())
        assertEquals("No sleep yet: sleep now until 08:30, then breakfast at 09:00. From tonight, in bed by 23:00.", Coach.tips(i).first())
        assertEquals(at(8, 30), Coach.wakeAlarm(i))
        // Asleep and up again: no alarm to offer.
        assertEquals(null, Coach.wakeAlarm(i.copy(nights = listOf(lateNight), now = at(9, 0))))
    }

    @Test
    fun `on his phone at 03-12 the plan held only tonight's sleep - the wake comes from the plan's own wake`() {
        // 2026-11-04, build 563: ring "Sleep 03:12–10:42", "then 12:27 Breakfast", and no alarm to offer.
        val plan = listOf(block("breakfast", 12, 27), block("supper", 19, 0))
        val i = Coach.Inputs(at(3, 12), emptyList(), awake = true, gymDone = setOf(tuesday.minusDays(1)), gymDays = weekdays, today = plan, stepsYesterday = null, carried = emptyList(), wake = LocalTime.of(10, 42))
        assertEquals(at(10, 40), Coach.wakeAlarm(i))
        assertEquals("No sleep yet: sleep now until 10:40, then breakfast at 12:27. From tonight, in bed by 23:00.", Coach.tips(i).first())
    }

    @Test
    fun `each line of the sheet has its own button, or none`() {
        assertEquals(Coach.Action.ALARM, Coach.actionOf("No sleep yet: sleep now until 10:40."))
        assertEquals(Coach.Action.TASKS, Coach.actionOf("Finish what's carried over: Edit video for publicity (since Mon)."))
        assertEquals(Coach.Action.TODAY, Coach.actionOf("No gym since Monday (2 gym days missed): go today at 17:00."))
        assertEquals(null, Coach.actionOf("Move more: 2,140 steps yesterday."))
    }

    @Test
    fun `Rotaract tonight is said once, with its time`() {
        val plan = today + RoutineItem("weekly:Rotaract", "Rotaract", at(19, 0), at(21, 0), null)
        val tips = Coach.tips(inputs(gymDone = setOf(tuesday.minusDays(1)), steps = 9_000, carried = emptyList()).copy(today = plan, nights = listOf(SleepNight(tuesday, LocalTime.of(22, 50), LocalTime.of(7, 0), 490))))
        assertEquals(listOf("Rotaract at 19:00 tonight: go, time with people is part of a good week."), tips)
    }

    @Test
    fun `after a late night, food is said at the plan's times`() {
        val tips = Coach.tips(inputs(gymDone = setOf(tuesday.minusDays(1)), steps = 9_000, carried = emptyList()))
        assertTrue(tips.toString(), tips.any { it == "Eat properly: breakfast at 09:15 and supper at 19:00, a real meal, not snacks." })
    }
}
