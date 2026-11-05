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
    fun `with nothing learned the offer is the evening, and every free day gets one, exam season or not`() {
        val slots = FilmSlots.plan(listOf(day(wed), day(sat, item("supper", sat, "19:00", "19:30"))), zone, morning)
        assertEquals(listOf(wed, sat), slots.map { it.date })
        assertEquals(LocalTime.of(17, 0), slots[1].start)
        assertEquals(360, slots[1].minutes)
    }

    @Test
    fun `an announced class is never watched over, its evening still can be`() {
        val classed = day(wed, item("class:COSC", wed, "11:00", "19:00"), heard = true)
        val slot = FilmSlots.plan(listOf(classed), zone, morning).single()
        assertEquals(LocalTime.of(19, 0), slot.start)
        assertFalse(slot.freeDay)
        val tight = day(wed, item("class:COSC", wed, "11:00", "21:30"), heard = true)
        assertTrue(FilmSlots.plan(listOf(tight), zone, morning).isEmpty())
    }

    @Test
    fun `something due, or a day he has answered, gets no offer`() {
        assertTrue(FilmSlots.plan(listOf(day(sat, due = true)), zone, morning).isEmpty())
        assertTrue(FilmSlots.plan(listOf(day(sat)), zone, morning, done = setOf(sat)).isEmpty())
    }

    @Test
    fun `his gaming hours are left alone`() {
        assertTrue(FilmSlots.plan(listOf(day(sat)), zone, morning, keepClear = { (11..21).toSet() }).isEmpty())
        assertEquals(LocalTime.of(19, 0), FilmSlots.plan(listOf(day(sat)), zone, morning, keepClear = { (11..18).toSet() }).single().start)
    }

    @Test
    fun `the score picks the hour - no fixed time`() {
        val sits = FilmSlots.Learned(score = { _, h -> if (h == 14) 2.0 else 0.0 })
        assertEquals(LocalTime.of(14, 0), FilmSlots.plan(listOf(day(sat)), zone, morning, learned = sits).single().start)
        val later = FilmSlots.Learned(score = { _, h -> if (h >= 20) 1.0 else 0.0 })
        assertEquals(LocalTime.of(20, 0), FilmSlots.plan(listOf(day(sat)), zone, morning, learned = later).single().start)
    }

    @Test
    fun `a day that usually has a class counts for less, and only the earned number of days are offered`() {
        val usual = day(wed, rate = 0.75)
        val free = day(sat)
        val one = FilmSlots.Learned(perWeek = 1)
        assertEquals(listOf(sat), FilmSlots.plan(listOf(day(wed.plusDays(1), rate = 0.75), free), zone, morning, learned = one).map { it.date })
        assertFalse(FilmSlots.plan(listOf(usual), zone, morning).single().freeDay)
    }

    @Test
    fun `a class announced on an offer ends it`() {
        val slot = FilmSlots.plan(listOf(day(sat)), zone, morning).single()
        assertTrue(FilmSlots.clashes(slot, day(sat, item("class:X", sat, "18:00", "19:00"))))
        assertFalse(FilmSlots.clashes(slot, day(sat, item("supper", sat, "18:00", "19:00"))))
    }

    private fun answer(band: Int, decision: String, ageDays: Long = 0) =
        com.jarvis.app.data.local.EventRow(at = NOW - ageDays * 86_400_000L, type = EventType.SUGGESTION_DECIDED, refId = "film", context = """{"kind":"film","band":$band,"dayType":"free","decision":"$decision"}""", outcome = decision)

    private val NOW = 1_800_000_000_000L

    @Test
    fun `he takes them at one hour and refuses at another, and the score follows`() {
        val c = FilmCooperation.of(listOf(answer(6, "taken"), answer(6, "taken"), answer(4, "declined"), answer(4, "declined")), NOW)
        assertTrue(c.at("free", 19) > 0.3)
        assertTrue(c.at("free", 13) < -0.3)
        assertEquals(0.0, c.at("weekend", 19), 0.001)
    }

    @Test
    fun `being ignored counts half, and old answers fade`() {
        val refused = FilmCooperation.of(listOf(answer(6, "declined"), answer(6, "declined")), NOW).at("free", 19)
        val ignored = FilmCooperation.of(listOf(answer(6, "ignored"), answer(6, "ignored")), NOW).at("free", 19)
        assertTrue(refused < ignored && ignored < 0)
        val old = FilmCooperation.of(listOf(answer(6, "declined", ageDays = 60), answer(6, "declined", ageDays = 60)), NOW).at("free", 19)
        assertTrue(old > refused)
    }

    @Test
    fun `the offers he earns - daily until the record says otherwise, never none`() {
        assertEquals(7, FilmCooperation.of(listOf(answer(6, "ignored")), NOW).perWeek)
        assertEquals(2, FilmCooperation.of(List(6) { answer(6, "ignored") }, NOW).perWeek)
        assertEquals(4, FilmCooperation.of(List(3) { answer(6, "ignored") } + answer(6, "taken"), NOW).perWeek)
        assertEquals(7, FilmCooperation.of(List(3) { answer(6, "taken") } + answer(6, "declined"), NOW).perWeek)
    }

    @Test
    fun `the learned pattern comes from the days a class was heard`() {
        val days = FilmSlots.datesOf(listOf("class:COSC 428:2026-11-04", "class:COSC 435:2026-11-04", "class:COSC 428:2026-10-28", "nonsense"))
        val rate = FilmSlots.classRate(days, wed)
        assertEquals(0.5, rate[java.time.DayOfWeek.WEDNESDAY]!!, 0.001)
        assertNull(rate[java.time.DayOfWeek.MONDAY])
    }
}
