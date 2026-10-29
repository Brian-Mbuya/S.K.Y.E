package com.jarvis.app.brain

import com.jarvis.app.sensors.UsageMark
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-10-13, Brian: "stop doing stuff for skye, train it to use my data to know what i want, even ask questions if
 * there's gaps in the data". Three weeks of made-up stays and apps stand in for his; what Skye learns, and what it asks.
 */
class LearnerTest {
    private val zone = ZoneId.of("Africa/Nairobi")
    private val now = ZonedDateTime.of(2026, 10, 14, 9, 0, 0, 0, zone)
    private val nowMs = now.toInstant().toEpochMilli()
    private fun at(daysAgo: Long, h: Int, m: Int = 0) = now.minusDays(daysAgo).withHour(h).withMinute(m).toInstant().toEpochMilli()
    private fun type(d: LocalDate) = if (d.dayOfWeek.value >= 6) "weekend" else "classday"

    private val game = "com.activision.callofduty.shooter"
    private val notes = "com.google.android.apps.docs"
    private val chat = "com.whatsapp"

    /** A run of [pkg] in front from [from] to [to]. */
    private fun run(pkg: String, from: Long, to: Long) = listOf(UsageMark(from, pkg, true), UsageMark(to, pkg, false))

    /** [days] days each with: KINGS 14:00–16:00, home from 17:00 to 23:30. */
    private fun weeks(days: List<Long>) =
        days.flatMap { d -> listOf(Learner.Stay("HOME", at(d, 7), at(d, 14)), Learner.Stay("KINGS", at(d, 14), at(d, 16)), Learner.Stay("CAMPUS", at(d, 16), at(d, 17)), Learner.Stay("HOME", at(d, 17), at(d, 23, 30))) }

    // Weekdays only: Tue 13, Mon 12, Wed 7, Tue 6, Mon 5 Oct, Wed 30 and Tue 29 Sep.
    private val days = listOf(1L, 2, 7, 8, 9, 14, 15)

    @Test
    fun `a place he keeps going to, with nothing to say what it is, becomes a question`() {
        val seen = Learner.observe(weeks(days), days.flatMap { run(chat, at(it, 14, 10), at(it, 14, 40)) }, nowMs, zone, ::type)
        val kings = seen.places.single { it.place == "KINGS" }
        assertEquals(7, kings.days)
        assertEquals(14 * 60, kings.minutes)
        val facts = Learner.facts(seen, emptyMap())
        val q = Learner.gaps(seen, facts).first { it.id.startsWith("learn.place.") }
        assertEquals("learn.place.KINGS", q.id)
        assertEquals("You've spent 14 h at Kings over 7 days, mostly afternoons. What do you do there?", q.ask)
        assertEquals(listOf("Studying", "Training", "Hanging out", "Work or a club", "Errands", "Something else"), q.options)
        // Campus is a known kind: never asked about.
        assertTrue(Learner.gaps(seen, facts).none { it.id == "learn.place.CAMPUS" })
    }

    @Test
    fun `his answer is a fact at once, and a study place is a study place everywhere`() {
        val seen = Learner.observe(weeks(days), emptyList(), nowMs, zone, ::type)
        val facts = Learner.facts(seen, mapOf("learn.place.KINGS" to Questions.Answer(listOf("Studying"), nowMs)))
        assertEquals(Learner.Purpose.STUDY, facts.places["KINGS"]!!.value)
        assertTrue(facts.places["KINGS"]!!.stated)
        assertEquals(setOf("KINGS"), facts.studyPlaces)
        assertTrue(Learner.gaps(seen, facts).none { it.id == "learn.place.KINGS" })
        StudyPlaces.learned = facts.studyPlaces
        try {
            assertTrue(StudyPlaces.isStudy("KINGS"))
        } finally {
            StudyPlaces.learned = emptySet()
        }
    }

    @Test
    fun `half his time there in study apps - Skye learns it without asking`() {
        val seen = Learner.observe(weeks(days), days.flatMap { run(notes, at(it, 14, 5), at(it, 15, 30)) + run(chat, at(it, 15, 30), at(it, 15, 50)) }, nowMs, zone, ::type)
        val facts = Learner.facts(seen, emptyMap())
        val kings = facts.places["KINGS"]!!
        assertEquals(Learner.Purpose.STUDY, kings.value)
        assertFalse(kings.stated)
        assertTrue(kings.why, kings.why.startsWith("study apps 595 of 735 min"))
        assertTrue(Learner.gaps(seen, facts).none { it.id == "learn.place.KINGS" })
    }

    @Test
    fun `evenings at home in games are gaming time, kept clear of offers`() {
        val seen = Learner.observe(weeks(days), days.flatMap { run(game, at(it, 18), at(it, 20, 30)) }, nowMs, zone, ::type)
        val facts = Learner.facts(seen, emptyMap())
        assertEquals(Learner.Doing.GAMING, facts.bands["classday|EVENING"]!!.value)
        assertEquals((17..20).toSet(), facts.keepFree("classday"))
        assertEquals(Learner.Doing.GAMING, facts.at("classday", 19)!!.value)
        assertNull(facts.at("weekend", 19))
    }

    @Test
    fun `evenings at home with the phone down - Skye asks what that time is`() {
        val seen = Learner.observe(weeks(days), emptyList(), nowMs, zone, ::type)
        val q = Learner.gaps(seen, Learner.facts(seen, emptyMap())).first { it.id == "learn.band.classday|EVENING" }
        assertEquals("Most class-day evenings (17:00–21:00) you're home: 7 of the last 14. What is that time usually?", q.ask)
        assertEquals(listOf("Gaming", "Studying", "Resting", "Cooking and chores", "It varies"), q.options)
        // Answered: kept, and the question goes.
        val facts = Learner.facts(seen, mapOf(q.id to Questions.Answer(listOf("Resting"), nowMs)))
        assertEquals(Learner.Doing.RESTING, facts.bands["classday|EVENING"]!!.value)
        assertTrue(Learner.gaps(seen, facts).none { it.id == q.id })
    }

    @Test
    fun `two why-are-you-home answers that agree are a fact`() {
        val seen = Learner.observe(weeks(days), emptyList(), nowMs, zone, ::type)
        val why = listOf(HomeWhy.Answer("2026-10-12", 0L, "RESTING", "classday", 18), HomeWhy.Answer("2026-10-13", 0L, "RESTING", "classday", 19))
        val facts = Learner.facts(seen, emptyMap(), why)
        assertEquals(Learner.Doing.RESTING, facts.bands["classday|EVENING"]!!.value)
        assertEquals("you said resting 2 times", facts.bands["classday|EVENING"]!!.why)
    }

    @Test
    fun `once is not a pattern - a new phone starts empty and asks nothing`() {
        val seen = Learner.observe(weeks(listOf(1L)), emptyList(), nowMs, zone, ::type)
        assertTrue(seen.places.isEmpty())
        assertTrue(seen.bands.isEmpty())
        assertTrue(Learner.gaps(seen, Learner.facts(seen, emptyMap())).isEmpty())
        assertTrue(Learner.gaps(null, Learner.Facts()).isEmpty())
    }
}
