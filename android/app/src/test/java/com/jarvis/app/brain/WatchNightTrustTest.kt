package com.jarvis.app.brain

import com.jarvis.app.sensors.SleepNight
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * She works out when he gets up by herself, from the phone, and a broken watch reading does not overrule it
 * (2026-11-13). On his phone the watch held 83- and 169-minute "nights" ending 00:58 and 02:41, copied across five
 * dates, while the phone saw him up between 07:45 and 11:17. His "usual wake" read 04:55.
 */
class WatchNightTrustTest {
    private val nairobi = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 11, 12, 21, 0, 0, 0, nairobi)

    /** The phone's mornings: first lit at [wakes], one per day back from yesterday. */
    private fun screen(wakes: List<LocalTime>): List<Pair<Long, Boolean>> =
        wakes.flatMapIndexed { i, wake ->
            val date = now.toLocalDate().minusDays(i + 1L)
            listOf(
                date.atTime(wake).atZone(nairobi).toInstant().toEpochMilli() to true,
                date.atTime(23, 30).atZone(nairobi).toInstant().toEpochMilli() to true,
            )
        }

    private val mornings = listOf(LocalTime.of(10, 5), LocalTime.of(9, 15), LocalTime.of(8, 30), LocalTime.of(11, 15), LocalTime.of(7, 45), LocalTime.of(9, 35), LocalTime.of(9, 0))

    private val staleWatch =
        (1L..5L).map { back ->
            val date = now.toLocalDate().minusDays(back)
            if (back <= 3) SleepNight(date, LocalTime.of(22, 10), LocalTime.of(0, 58), 83) else SleepNight(date, LocalTime.of(22, 57), LocalTime.of(2, 41), 169)
        }

    @Test
    fun `the phone's mornings alone say about nine`() {
        assertEquals(LocalTime.of(9, 15), RhythmAnalytics.usualWake(screen(mornings), now))
    }

    @Test
    fun `short watch nights do not move it`() {
        assertEquals(LocalTime.of(9, 15), RhythmAnalytics.usualWake(screen(mornings), now, staleWatch))
    }

    @Test
    fun `a real watch night still wins its date`() {
        val real = (1L..7L).map { back -> SleepNight(now.toLocalDate().minusDays(back), LocalTime.of(0, 30), LocalTime.of(8, 0), 450) }
        assertEquals(LocalTime.of(8, 0), RhythmAnalytics.usualWake(screen(mornings), now, real))
    }

    @Test
    fun `under three hours is not a night`() {
        assertEquals(emptyList<SleepNight>(), RhythmAnalytics.trusted(staleWatch))
    }

    @Test
    fun `awake at four, his screen is lit - the nights from his touches say when he really got up`() {
        // What build 633 showed: watch set aside, and still "usual wake 05:15", because the screen was first lit after
        // 04:00 at about five on the nights he was still up.
        val litAtFive = screen(List(7) { LocalTime.of(5, 0).plusMinutes(it * 5L) })
        assertEquals(LocalTime.of(5, 15), RhythmAnalytics.usualWake(litAtFive, now, RhythmAnalytics.trusted(staleWatch)))
        val wakes = listOf(LocalTime.of(6, 5), LocalTime.of(7, 43), LocalTime.of(10, 5), LocalTime.of(9, 16), LocalTime.of(11, 17), LocalTime.of(7, 45), LocalTime.of(9, 34))
        val phoneNights = wakes.mapIndexed { i, wake -> SleepNight(now.toLocalDate().minusDays(i + 1L), LocalTime.of(2, 0), wake, 300) }
        val witnessed = RhythmAnalytics.witnessed(staleWatch, phoneNights)
        assertEquals(7, witnessed.size)
        assertEquals(LocalTime.of(9, 15), RhythmAnalytics.usualWake(litAtFive, now, witnessed))
    }

    @Test
    fun `a believable watch night still wins its date over the phone's`() {
        val day = now.toLocalDate().minusDays(1)
        val watch = listOf(SleepNight(day, LocalTime.of(0, 30), LocalTime.of(8, 0), 450))
        val phone = listOf(SleepNight(day, LocalTime.of(1, 0), LocalTime.of(9, 0), 480))
        assertEquals(LocalTime.of(8, 0), RhythmAnalytics.witnessed(watch, phone).single().wake)
    }
}
