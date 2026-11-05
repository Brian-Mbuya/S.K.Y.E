package com.jarvis.app.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.brain.FilmSlots
import com.jarvis.app.brain.Questions
import com.jarvis.app.capture.Checklists
import com.jarvis.app.data.remote.FilmChoice
import com.jarvis.app.data.remote.FilmLine
import com.jarvis.app.data.remote.FilmSlate
import com.jarvis.app.data.remote.FilmStatus
import com.jarvis.app.data.remote.FilmTitleOut
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A slot walked through as Skye's questions, with the Dell off (2026-11-04). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FilmBookTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Africa/Nairobi")
    private val at: ZonedDateTime = ZonedDateTime.of(2026, 11, 7, 16, 5, 0, 0, zone)
    private val slot = FilmSlots.Slot(at.toLocalDate(), LocalTime.of(16, 0), 240, freeDay = true)

    private val warm = FilmTitleOut("tt1", "movie", "Warm One", 2015, 100, rating = 7.8, traits = mapOf("comfort" to 3, "funny" to 2), tone = "light", pitch = "A gentle one.")
    private val dark = FilmTitleOut("tt2", "movie", "Dark One", 2010, 110, rating = 8.5, traits = mapOf("devastating" to 3), tone = "heavy", pitch = "It hurts.")

    private fun slate(list: List<FilmLine> = emptyList()) =
        FilmSlate(titles = listOf(warm, dark), taste = mapOf("devastating" to 0.8, "funny" to 0.7), list = list, status = FilmStatus(3548, 2))

    private fun answer(q: Questions.Question, value: String) = Questions.answer(context, q.id, listOf(value), at.toInstant().toEpochMilli())

    @Before
    fun clean() {
        listOf("jarvis_films", "skye_questions").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        FilmBook.keep(context, slate())
        FilmBook.keepPlan(context, listOf(slot))
    }

    @Test
    fun `no slot now, nothing asked`() {
        assertNull(FilmBook.question(context, at.minusHours(3)))
        assertNull(FilmBook.question(context, at.plusHours(3)))
    }

    @Test
    fun `mood, then the pick for that mood, then how it was, then a verdict to send`() {
        val mood = FilmBook.question(context, at)!!
        assertTrue(mood.id.startsWith(FilmBook.MOOD))
        assertEquals(listOf("Motivated", "Lonely", "Depressed", "Okay", "Happy", "Wreck me", FilmBook.NOT_NOW), mood.options)
        answer(mood, "Depressed")

        val pick = FilmBook.question(context, at)!!
        assertTrue(pick.id.startsWith(FilmBook.PICK))
        assertEquals("Warm One", pick.options.first())
        assertTrue(pick.why, "A gentle one." in pick.why && "Warm One · 2015 · 1h 40 · light · 7.8" in pick.why)
        answer(pick, "Warm One")

        assertEquals("Warm One", FilmBook.watching(context)?.title)
        assertFalse(FilmBook.titles(context).any { it.imdbId == "tt1" })
        // Still watching: not asked yet.
        assertNull(FilmBook.question(context, at.withHour(9)))

        val later = at.plusMinutes(101)
        val how = FilmBook.question(context, later)!!
        assertEquals("How was Warm One?", how.ask)
        answer(how, "Loved it")
        assertNull(FilmBook.watching(context))
        assertNull(FilmBook.question(context, later))
    }

    @Test
    fun `not now is the slot refused, and it stops asking`() {
        answer(FilmBook.question(context, at)!!, FilmBook.NOT_NOW)
        assertNull(FilmBook.question(context, at))
    }

    @Test
    fun `an offer left unanswered past its moment is over`() {
        val late = at.plusHours(2)
        assertNull(FilmBook.question(context, late))
        assertTrue(FilmBook.plan(context).single().date == at.toLocalDate())
    }

    @Test
    fun `didn't watch it puts the title back`() {
        answer(FilmBook.question(context, at)!!, "Happy")
        answer(FilmBook.question(context, at)!!, "Dark One")
        val how = FilmBook.question(context, at.plusMinutes(111))!!
        answer(how, FilmBook.DIDNT)
        assertTrue(FilmBook.titles(context).any { it.imdbId == "tt2" })
    }

    @Test
    fun `with nothing judged yet he is not asked how he is`() {
        FilmBook.keep(context, FilmSlate())
        assertNull(FilmBook.question(context, at))
    }

    @Test
    fun `which one is asked once, and his answer is kept for the Dell`() {
        val line = FilmLine("Hannibal", status = "ask", choices = listOf(FilmChoice("tt3", "Hannibal (2013 series, 8.5)"), FilmChoice("tt4", "Hannibal (2001 film, 6.8)")))
        FilmBook.keep(context, slate(listOf(line)))
        val q = FilmBook.whichQuestions(context).single()
        assertEquals(listOf("Hannibal (2013 series, 8.5)", "Hannibal (2001 film, 6.8)", "Not sure"), q.options)
        answer(q, "Hannibal (2013 series, 8.5)")
        assertTrue(FilmBook.whichQuestions(context).isEmpty())
    }

    @Test
    fun `only a task named for films is read as his list, ticks and all`() {
        Checklists.put(context, "movie checklist", listOf("Memento", "Inception"))
        Checklists.toggle(context, "movie checklist", 1)
        Checklists.put(context, "pack for Nairobi", listOf("charger", "ID"))
        assertEquals(listOf("Memento" to false, "Inception" to true), FilmBook.listItems(context).map { it.text to it.done })
    }

    @Test
    fun `HOME names what is ready only before a slot today, and the worker wakes for it`() {
        val morning = at.withHour(9).withMinute(0)
        assertTrue(FilmBook.today(context, morning)!!.startsWith("16:00 · "))
        assertNull(FilmBook.today(context, at))
        assertNull(FilmBook.today(context, morning.minusDays(1)))
        assertEquals(listOf(at.withMinute(0)), FilmBook.ticks(context, morning))
    }
}
