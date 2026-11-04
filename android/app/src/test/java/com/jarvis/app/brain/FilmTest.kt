package com.jarvis.app.brain

import com.jarvis.app.brain.FilmPick.Mood
import com.jarvis.app.brain.FilmPick.Moment
import com.jarvis.app.brain.FilmPick.Title
import com.jarvis.app.sensors.RoutineItem
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What to watch and when (2026-11-04): the mood he states decides, and a slot never sits on a class. */
class FilmTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val taste = mapOf("romance" to 1.0, "funny" to 0.7, "devastating" to 0.8, "twist" to 0.6, "mind_game" to 0.5, "mastery" to 0.6, "uplifting" to 0.5, "comfort" to 0.1)

    private fun t(id: String, traits: Map<String, Int>, tone: String = "medium", run: Int = 110, rating: Double = 8.0, kind: String = "movie", onList: Boolean = false) =
        Title(id, kind, id, 2010, run, rating, traits, tone, "pitch", onList)

    private val romcom = t("romcom", mapOf("romance" to 3, "funny" to 2), "light")
    private val tragedy = t("tragedy", mapOf("devastating" to 3, "romance" to 1), "heavy")
    private val bleak = t("bleak", mapOf("villain_wins" to 3, "twist" to 2), "heavy")
    private val rise = t("rise", mapOf("mastery" to 3, "uplifting" to 2))
    private val warm = t("warm", mapOf("comfort" to 3, "friendship" to 2), "light")
    private val all = listOf(romcom, tragedy, bleak, rise, warm)

    private fun best(m: Moment) = FilmPick.pick(all, taste, m).first().title.imdbId

    @Test
    fun `the mood he states decides what leads`() {
        assertEquals("rise", best(Moment(Mood.MOTIVATED, 180)))
        assertEquals("tragedy", best(Moment(Mood.WRECK_ME, 180)))
        assertEquals("romcom", best(Moment(Mood.HAPPY, 180)))
    }

    @Test
    fun `a low mood leads with warmth and never with the bleakest`() {
        val picks = FilmPick.pick(all, taste, Moment(Mood.DEPRESSED, 180)).map { it.title.imdbId }
        assertTrue(picks.first() in setOf("warm", "romcom"))
        assertFalse("bleak" in picks.take(2))
        assertNotEquals("tragedy", best(Moment(Mood.LONELY, 180)))
    }

    @Test
    fun `a film the time cannot hold is not offered, a series is told in episodes`() {
        val long = t("long", mapOf("romance" to 3, "funny" to 3), run = 200)
        val show = t("show", mapOf("funny" to 2), run = 45, kind = "series")
        val picks = FilmPick.pick(listOf(long, show), taste, Moment(Mood.HAPPY, 150))
        assertEquals(listOf("show"), picks.map { it.title.imdbId })
        assertEquals("3 episodes in your 2h 30", picks[0].fits)
    }

    @Test
    fun `tired, a heavy story falls back, and the same kind does not lead twice`() {
        assertTrue(FilmPick.score(tragedy, taste, Moment(Mood.OKAY, 180, tired = true)) < FilmPick.score(tragedy, taste, Moment(Mood.OKAY, 180)))
        assertTrue(FilmPick.score(romcom, taste, Moment(Mood.OKAY, 180, lastTop = "romance")) < FilmPick.score(romcom, taste, Moment(Mood.OKAY, 180)))
    }

    @Test
    fun `picks are different kinds of story, each says why in plain words`() {
        val a = t("a", mapOf("romance" to 3))
        val b = t("b", mapOf("romance" to 3))
        val c = t("c", mapOf("twist" to 3), onList = true)
        val picks = FilmPick.pick(listOf(a, b, c), taste, Moment(Mood.OKAY, 180), n = 2)
        assertEquals(setOf("romance", "twist"), picks.map { it.title.top }.toSet())
        assertEquals("a big twist · on your list", picks.first { it.title.imdbId == "c" }.why)
    }

    // --- slots ------------------------------------------------------------------------------------------

    private val wed = LocalDate.of(2026, 11, 4)
    private val sat = LocalDate.of(2026, 11, 7)

    private fun item(key: String, day: LocalDate, from: String, to: String) =
        RoutineItem(key, key, day.atTime(LocalTime.parse(from)).atZone(zone), day.atTime(LocalTime.parse(to)).atZone(zone), null)

    private fun day(date: LocalDate, vararg items: RoutineItem, heard: Boolean = false, rate: Double = 0.0, due: Boolean = false) =
        FilmSlots.Day(date, items.toList() + item("wind_down", date, "23:00", "23:30"), heard, rate, due)

    private val morning = wed.atTime(9, 0).atZone(zone)

    @Test
    fun `a free day's slot starts in the afternoon and runs to bed, meals do not count`() {
        val slot = FilmSlots.plan(listOf(day(sat, item("supper", sat, "19:00", "19:30"))), zone, morning).single()
        assertEquals(LocalTime.of(16, 0), slot.start)
        assertEquals(420, slot.minutes)
        assertTrue(slot.freeDay)
    }

    @Test
    fun `an announced class is never watched over, and the day stops being free`() {
        val classed = day(wed, item("class:COSC", wed, "19:00", "21:00"), heard = true)
        val weekend = day(sat)
        val slots = FilmSlots.plan(listOf(classed, weekend), zone, morning)
        assertEquals(listOf(sat), slots.map { it.date })
    }

    @Test
    fun `a weekday that usually has a class is not a free day, however empty it looks`() {
        assertFalse(FilmSlots.plan(listOf(day(wed, rate = 0.75)), zone, morning).any { it.freeDay })
        assertTrue(FilmSlots.plan(listOf(day(wed, rate = 0.25)), zone, morning).single().freeDay)
    }

    @Test
    fun `a week of classes still gets one evening, something due gets none, exam season one`() {
        val busy = day(wed, item("class:X", wed, "11:00", "17:30"), heard = true)
        assertEquals(LocalTime.of(17, 30), FilmSlots.gap(busy, zone, emptySet())!!.start)
        val evening = day(wed, item("class:X", wed, "11:00", "18:30"), heard = true)
        assertEquals(LocalTime.of(18, 30), FilmSlots.plan(listOf(evening), zone, morning).single().start)
        assertTrue(FilmSlots.plan(listOf(day(sat, due = true)), zone, morning).isEmpty())
        val free = (0L..3L).map { day(sat.plusDays(it)) }
        assertEquals(3, FilmSlots.plan(free, zone, morning).size)
        assertEquals(1, FilmSlots.plan(free, zone, morning, examSeason = true).size)
    }

    @Test
    fun `his gaming hours are left alone, a slot he refused is not offered again`() {
        val slot = FilmSlots.plan(listOf(day(sat)), zone, morning, keepClear = { (11..21).toSet() }).singleOrNull()
        assertNull(slot)
        val refused = FilmSlots.plan(listOf(day(sat)), zone, morning).single().id
        assertTrue(FilmSlots.plan(listOf(day(sat)), zone, morning, declined = setOf(refused)).isEmpty())
    }

    @Test
    fun `his record moves the slot - the hour he takes films, away from hours he refuses, to when he is home`() {
        val free = listOf(day(sat))
        assertEquals(LocalTime.of(18, 0), FilmSlots.plan(free, zone, morning, learned = FilmSlots.Learned(preferredHour = { 18 })).single().start)
        assertEquals(LocalTime.of(19, 0), FilmSlots.plan(free, zone, morning, learned = FilmSlots.Learned(avoid = { _, h -> h in 11..18 })).single().start)
        assertEquals(LocalTime.of(19, 0), FilmSlots.plan(free, zone, morning, learned = FilmSlots.Learned(homeRate = { _, h -> if (h >= 19) 0.8 else 0.1 })).single().start)
    }

    @Test
    fun `where he usually is comes from his stays, and says nothing on a thin record`() {
        fun ms(d: LocalDate, h: Int) = d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
        val stays = (0L..3L).map { sat.minusWeeks(it) }.map { ms(it, 18) to ms(it, 22) }
        val rate = FilmHome.rates(stays, zone) { "weekend" }
        assertEquals(1.0, rate("weekend", 19)!!, 0.001)
        assertEquals(0.0, rate("weekend", 12)!!, 0.001)
        assertNull(FilmHome.rates(stays.take(2), zone) { "weekend" }("weekend", 19))
    }

    @Test
    fun `the learned pattern comes from the days a class was heard`() {
        val days = FilmSlots.datesOf(listOf("class:COSC 428:2026-11-04", "class:COSC 435:2026-11-04", "class:COSC 428:2026-10-28", "nonsense"))
        val rate = FilmSlots.classRate(days, wed)
        assertEquals(0.5, rate[java.time.DayOfWeek.WEDNESDAY]!!, 0.001)
        assertNull(rate[java.time.DayOfWeek.MONDAY])
    }
}
