package com.jarvis.app.ai

import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.Learner
import com.jarvis.app.brain.Questions
import com.jarvis.app.data.local.EventRow
import com.jarvis.app.data.remote.ReflectProposal
import com.jarvis.app.sensors.UsageMark
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-13, Brian: "i hope skye is using the p4 … does it even process my stuff". Yesterday goes to the P4 as a
 * digest of the phone's own readings; what comes back is a card and a guess on Skye's questions, never a fact.
 */
class NightlyTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val day = LocalDate.of(2026, 10, 13)
    private fun ms(h: Int, m: Int = 0) = ZonedDateTime.of(day.atTime(h, m), zone).toInstant().toEpochMilli()
    private fun change(place: String, h: Int, m: Int) = EventRow(at = ms(h, m), type = EventType.PLACE_CHANGED, refId = place, context = null, outcome = null)

    @Test
    fun `yesterday as a digest - his stays with what was open, home stretches, body, chats, what Skye knows and does not`() {
        val changes = listOf(change("HOME", 0, 5), change("HILLSIDE", 16, 53), change("GYM", 18, 32), change("HOME", 19, 5))
        val marks = listOf(UsageMark(ms(17, 0), "com.google.android.apps.docs", true), UsageMark(ms(17, 40), "com.google.android.apps.docs", false), UsageMark(ms(20, 0), "com.activision.callofduty.shooter", true), UsageMark(ms(22, 0), "com.activision.callofduty.shooter", false))
        val facts = Learner.Facts(places = mapOf("HILLSIDE" to Learner.Fact(Learner.Purpose.STUDY, true, "you said so")))
        val d = Nightly.digest(day, zone, changes, marks, "classday", 4902, 83, 88, listOf(18 * 60 + 40 to 101, 20 * 60 to 117), 370, mapOf("GDG Core Team" to 23), facts, listOf("band:classday|LATE"))
        assertEquals("Tuesday 13 Oct 2026", d.day)
        assertEquals(listOf("HILLSIDE 16:53–18:32 99 {study=40}", "GYM 18:32–19:05 33 {}"), d.stays.map { "${it.place} ${it.start}–${it.end} ${it.minutes} ${it.apps}" })
        assertEquals(listOf("classday|MORNING", "classday|AFTERNOON", "classday|EVENING", "classday|LATE"), d.home.map { it.key })
        assertEquals(mapOf("game" to 59), d.home.single { it.key == "classday|EVENING" }.apps)
        assertEquals(117, d.peakPulse)
        // The pulse at each place: 101 at the gym at 18:40, nothing logged at Hillside.
        assertEquals(listOf(null, 101), d.stays.map { it.peakPulse })
        assertEquals(mapOf("place:HILLSIDE" to "Studying"), d.known)
        assertEquals(listOf("band:classday|LATE"), d.open)
    }

    @Test
    fun `hours the phone was not ticking go to the P4 as quiet, not as a day`() {
        // Brief v2: "HiOS is known to delay background work … learning should note days with large holes".
        val ticks = (0..95).map { ms(0) + it * 15 * 60_000L }.filterNot { it in ms(2, 10) + 1 until ms(6, 40) }
        assertEquals(listOf(ms(2, 0) to ms(6, 45)), Nightly.holes(ticks, ms(0), (ms(23, 59) + 60_000L)))
        val d = Nightly.digest(day, zone, emptyList(), emptyList(), "classday", null, null, null, emptyList(), null, emptyMap(), Learner.Facts(), emptyList(), ticks = ticks)
        assertEquals(listOf("02:00–06:45"), d.quiet)
        // No ticks at all is not a day with a hole in it; it is a day the phone knows nothing of.
        assertEquals(emptyList<Pair<Long, Long>>(), Nightly.holes(emptyList(), ms(0), (ms(23, 59) + 60_000L)))
    }

    @Test
    fun `a record steers the guess while it is fresh, and nothing does once it is past review`() {
        // Brief v2: "If the Dell is off for two weeks, the phone must not act on old conclusions as if fresh."
        val today = LocalDate.of(2026, 10, 20)
        val week = com.jarvis.app.data.local.RecordRow("w", "week:2026-10-12", "band:classday|EVENING", "routine", "class-day evening (17:00–21:00) at home: Gaming (games most evenings)", "Gaming", "proposed", 0, "2026-10-18T16:05:00+00:00", "m", 0)
        val day = week.copy(id = "d", source = "digest:2026-10-19", kind = "preference", claim = "class-day evening (17:00–21:00) at home: Resting", value = "Resting")
        // dao.active already left out anything past review; the week's pattern comes first.
        assertEquals(ReflectProposal("band:classday|EVENING", "Gaming", "games most evenings"), Nightly.guessOf("band:classday|EVENING", listOf(week, day), emptyList(), today))
        // An old reading's proposal from before records: only for a fortnight, and never over a record for the key.
        val old = Nightly.Read("2026-10-01", 0, proposals = listOf(ReflectProposal("place:KINGS", "Hanging out")))
        val recent = Nightly.Read("2026-10-15", 0, proposals = listOf(ReflectProposal("place:FIELD", "Training")))
        assertNull(Nightly.guessOf("place:KINGS", emptyList(), listOf(old), today))
        assertEquals("Training", Nightly.guessOf("place:FIELD", emptyList(), listOf(recent), today)?.value)
        assertNull(Nightly.guessOf("place:FIELD", listOf(week.copy(key = "place:FIELD", value = null)), listOf(recent), today))
    }

    @Test
    fun `what the P4 reads of a day is that day - awake hours at home, people not companies, its own open questions`() {
        // 2026-10-14, the P4's first reads of his week: a Saturday's sleep-in read as "at home, little on the phone"
        // → "Studying", the guess filed under class-day mornings, and JTL's 216 bundle texts listed as a chat.
        val saturday = LocalDate.of(2026, 10, 10)
        fun at(h: Int, m: Int = 0) = ZonedDateTime.of(saturday.atTime(h, m), zone).toInstant().toEpochMilli()
        val changes = listOf(EventRow(at = at(0, 1), type = EventType.PLACE_CHANGED, refId = "HOME", context = null, outcome = null), EventRow(at = at(10, 37), type = EventType.PLACE_CHANGED, refId = "CAMPUS", context = null, outcome = null), EventRow(at = at(11, 22), type = EventType.PLACE_CHANGED, refId = "HOME", context = null, outcome = null))
        val night = com.jarvis.app.sensors.SleepNight(saturday, java.time.LocalTime.of(2, 12), java.time.LocalTime.of(9, 49), 457)
        val open = listOf("band:classday|MORNING", "band:weekend|MORNING", "band:weekend|AFTERNOON", "place:CAMPUS", "place:KINGS")
        val d =
            Nightly.digest(
                saturday, zone, changes, emptyList(), "weekend", null, null, null, emptyList(), 457, mapOf("JTL" to 216, "GDG Chuka Main" to 53, "Safaricom" to 16, "Mum" to 4, "22141" to 3), Learner.Facts(), open,
                untilMs = at(16), asleep = listOf(Nightly.span(night, zone)),
            )
        // 08:00–11:59: home until 09:49 asleep, then awake 09:49–10:37 (48 min), out 10:37–11:22, home 11:22–11:59
        // (37): 85 awake minutes, under a block's 90 — the sleep had made it 157 and "at home, little on the phone".
        assertTrue(d.home.toString(), d.home.none { it.key == "weekend|MORNING" })
        assertEquals(240, d.home.single { it.key == "weekend|AFTERNOON" }.minutes)
        assertEquals(mapOf("GDG Chuka Main" to 53, "Mum" to 4), d.chats)
        assertEquals(listOf("band:weekend|AFTERNOON", "place:CAMPUS"), d.open)
        // A night that began before midnight is the evening before.
        val late = com.jarvis.app.sensors.SleepNight(saturday, java.time.LocalTime.of(22, 10), java.time.LocalTime.of(3, 25), 315)
        assertEquals(ZonedDateTime.of(saturday.minusDays(1).atTime(22, 10), zone).toInstant().toEpochMilli(), Nightly.span(late, zone).first)
    }

    @Test
    fun `the P4's guess goes first on Skye's question, said, never taken as the answer`() {
        val q = Questions.Question("learn.place.KINGS", "You've spent 14 h at Kings over 7 days, mostly afternoons. What do you do there?", "", Questions.Kind.ONE, Learner.Purpose.entries.map { it.said })
        val g = Learner.withGuess(q, ReflectProposal("place:KINGS", "Hanging out", "game 55 min there"))
        assertEquals("You've spent 14 h at Kings over 7 days, mostly afternoons. Skye's guess: hanging out (game 55 min there). What do you do there?", g.ask)
        assertEquals("Hanging out", g.options.first())
        assertEquals(q.options.toSet(), g.options.toSet())
        // A guess outside the list changes nothing.
        assertEquals(q, Learner.withGuess(q, ReflectProposal("place:KINGS", "Partying")))
        assertEquals("place:KINGS", Nightly.keyOf("learn.place.KINGS"))
        assertEquals("band:classday|EVENING", Nightly.keyOf("learn.band.classday|EVENING"))
        assertNull(Nightly.keyOf("study.project"))
    }

    @Test
    fun `a day as the P4 read it is a card when it arrives, in the daytime, for the last three days`() {
        val read = Nightly.Read("2026-10-13", 0L, "You were at Hillside 16:53–18:32.")
        val morning = ZonedDateTime.of(2026, 10, 14, 7, 30, 0, 0, zone)
        val n = Nightly.notice(read, morning, awake = true, inClass = false)!!
        assertEquals("day:2026-10-13", n.key)
        assertEquals("Yesterday, as Skye saw it", n.title)
        assertEquals("You were at Hillside 16:53–18:32.", n.body)
        // The Dell read Tuesday on Thursday: still said, by its name.
        assertEquals("Tuesday, as Skye saw it", Nightly.notice(read, morning.plusDays(2).withHour(13), awake = true, inClass = false)!!.title)
        assertNull(Nightly.notice(read, morning.plusDays(4), awake = true, inClass = false))
        assertNull(Nightly.notice(read, morning.withHour(23), awake = true, inClass = false))
        assertNull(Nightly.notice(read.copy(summary = ""), morning, awake = true, inClass = false))
        assertNull(Nightly.notice(read, morning, awake = true, inClass = true))
        assertTrue(Nightly.notice(read, morning, awake = false, inClass = false) == null)
    }

    @Test
    fun `each finished day is queued once, up to a week back, oldest first, whatever the Dell is doing`() {
        val today = LocalDate.of(2026, 10, 17)
        // A fresh install: the week before goes out, so the P4 has a backlog at once.
        assertEquals((7L downTo 1L).map { today.minusDays(it) }, Nightly.toQueue(today) { false })
        // The Dell off since Tuesday: the days queued already wait in the outbox; only the new one is built.
        val queued = setOf(LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 11), LocalDate.of(2026, 10, 12), LocalDate.of(2026, 10, 13), LocalDate.of(2026, 10, 14), LocalDate.of(2026, 10, 15))
        assertEquals(listOf(LocalDate.of(2026, 10, 16)), Nightly.toQueue(today) { it in queued })
        // Today is never queued: it is not finished.
        assertTrue(Nightly.toQueue(today) { false }.none { it == today })
    }

    @Test
    fun `the phone keeps what the Dell read, and guesses come from its own copy`() {
        val row = com.jarvis.app.data.local.ReflectionRow("digest:2026-10-13", "2026-10-13", "You were at Kings.", "[{\"key\":\"place:KINGS\",\"value\":\"Hanging out\",\"because\":\"games 55 min there\"}]", "2026-10-14T09:00:00+00:00", "m", 5L)
        val read = Nightly.readOf(row)
        assertEquals("2026-10-13", read.day)
        assertEquals(ReflectProposal("place:KINGS", "Hanging out", "games 55 min there"), read.proposals.single())
    }
}
