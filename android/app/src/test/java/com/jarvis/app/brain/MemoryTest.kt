package com.jarvis.app.brain

import com.jarvis.app.data.local.CachedSlot
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.sensors.SleepNight
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Memory by kind, with samples and decay; relationships as associations, never causes (§21, §22). */
class MemoryTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 20, 12, 0, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()
    private fun daysAgo(d: Long) = nowMs - d * 86_400_000L

    @Test
    fun `a pattern halves every three weeks unseen, and a stated thing does not age`() {
        val pattern = Belief(MemoryKind.PATTERN, "leaves 17 min early", 0.8, 6, daysAgo(21), "class log")
        assertEquals(0.4, pattern.decayed(nowMs), 1e-9)
        assertEquals(0.8, pattern.copy(lastObserved = nowMs).decayed(nowMs), 1e-9)
        val fact = Belief(MemoryKind.PREFERENCE, "up at 06:30", 1.0, null, daysAgo(400), "his words")
        assertEquals(1.0, fact.decayed(nowMs), 1e-9)
    }

    private fun departure(week: Long, lead: Long): Departure {
        val start = ZonedDateTime.of(2026, 10, 20, 16, 0, 0, 0, zone).minusWeeks(week)
        return Departure("class:COSC 464:${start.toLocalDate()}", "COSC 464", start, start.minusMinutes(lead).toInstant().toEpochMilli())
    }

    @Test
    fun `beliefs come by kind, patterns need samples, and a dropped habit fades out`() {
        val slot = CachedSlot("s", "c", "COSC 464", "E-com", 1, "16:00", "18:00", "SRP B01A", "Africa/Nairobi")
        val ctx = Fixtures.context(now, slots = listOf(slot))
        val fresh = Memory.beliefs(ctx, departures = listOf(departure(1, 17), departure(2, 15), departure(3, 18), departure(4, 20)))
        assertTrue(fresh.any { it.kind == MemoryKind.FACT && it.statement.startsWith("COSC 464") })
        assertTrue(fresh.any { it.kind == MemoryKind.PREFERENCE && it.statement.startsWith("Budget") })
        val habit = fresh.single { it.kind == MemoryKind.PATTERN }
        assertTrue(habit.statement, habit.statement.contains("17 min before COSC 464"))
        assertEquals(4, habit.samples)
        // Two departures: no pattern yet.
        assertFalse(Memory.beliefs(ctx, departures = listOf(departure(1, 17), departure(2, 15))).any { it.kind == MemoryKind.PATTERN })
        // The same habit, last seen five months ago, has faded below the line.
        val stale = listOf(departure(21, 17), departure(22, 15), departure(23, 18), departure(24, 20))
        assertFalse(Memory.beliefs(ctx, departures = stale).any { it.kind == MemoryKind.PATTERN })
    }

    @Test
    fun `associations are listed as patterns, labelled as associations`() {
        val a = Association("sleep", "gym", 0.6, 18, "After a shorter night, you started the gym 2 of 9 times; after a longer night, 7 of 9 times (18 days, ρ 0.60) — an association, not a cause.")
        val b = Memory.beliefs(Fixtures.context(now), associations = listOf(a)).single { it.source == "association, not a cause" }
        assertEquals(MemoryKind.PATTERN, b.kind)
        assertTrue(b.statement.endsWith("an association, not a cause."))
    }

    // --- associations --------------------------------------------------------------------

    @Test
    fun `spearman handles ties and constant series`() {
        assertEquals(listOf(1.5, 1.5, 3.0), Associations.ranks(listOf(2.0, 2.0, 5.0)))
        assertEquals(1.0, Associations.spearman(listOf(1.0, 2.0, 3.0, 4.0), listOf(10.0, 20.0, 30.0, 40.0)), 1e-9)
        assertEquals(-1.0, Associations.spearman(listOf(1.0, 2.0, 3.0, 4.0), listOf(4.0, 3.0, 2.0, 1.0)), 1e-9)
        assertEquals(0.0, Associations.spearman(listOf(1.0, 2.0, 3.0), listOf(5.0, 5.0, 5.0)), 1e-9)
    }

    private fun day(i: Int) = LocalDate.of(2026, 9, 1).plusDays(i.toLong())

    @Test
    fun `a short night going with a skipped gym is found, and said with its numbers`() {
        // 20 days: under 6 h the gym is mostly skipped; over 7 h mostly started.
        val nights = (0 until 20).map { i -> SleepNight(day(i), LocalTime.of(23, 30), LocalTime.of(6, 30), if (i % 2 == 0) 340 + i else 440 + i) }
        val states =
            (0 until 20).map { i ->
                val started = if (i % 2 == 0) i % 6 == 0 else i != 7
                EventRow(at = 0, type = EventType.INTERVENTION_STATE, refId = "routine:gym:${day(i)}", context = null, outcome = if (started) "in_progress" else "missed")
            }
        val found = Associations.find(listOf(Associations.sleep(nights), Associations.gym(states))).single()
        assertEquals("sleep", found.a)
        assertEquals("gym", found.b)
        assertTrue(found.rho > 0.4)
        assertTrue(found.statement, found.statement.startsWith("After a shorter night, you started the gym"))
        assertTrue(found.statement.endsWith("— an association, not a cause."))
    }

    @Test
    fun `too few days, or a weak link, says nothing`() {
        val nights = (0 until 10).map { i -> SleepNight(day(i), LocalTime.of(23, 30), LocalTime.of(6, 30), 300 + i * 20) }
        val states = (0 until 10).map { i -> EventRow(at = 0, type = EventType.INTERVENTION_STATE, refId = "routine:gym:${day(i)}", context = null, outcome = if (i > 4) "in_progress" else "missed") }
        assertTrue("ten days is not enough", Associations.find(listOf(Associations.sleep(nights), Associations.gym(states))).isEmpty())
        // Twenty days with no pattern at all.
        val flat = (0 until 20).map { i -> SleepNight(day(i), LocalTime.of(23, 30), LocalTime.of(6, 30), 400 + (i * 7) % 11) }
        val coin = (0 until 20).map { i -> EventRow(at = 0, type = EventType.INTERVENTION_STATE, refId = "routine:gym:${day(i)}", context = null, outcome = if (i % 3 == 0) "missed" else "in_progress") }
        assertTrue(Associations.find(listOf(Associations.sleep(flat), Associations.gym(coin))).isEmpty())
    }
}
