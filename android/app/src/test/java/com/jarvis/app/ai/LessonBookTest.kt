package com.jarvis.app.ai

import com.jarvis.app.data.local.HeardMessage
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The P4 as the phone model's teacher (2026-10-15): its corrections come back as lessons the model reads by. */
class LessonBookTest {
    private fun lesson(id: String, text: String, kind: String, phone: String = "fyi", at: String = "2026-10-15T09:00:00+00:00") =
        LessonBook.Lesson(id, "GDG Chuka Main", text, phone, kind, at)

    private val taught =
        listOf(
            lesson("a", "Hackathon briefing at the main hall 4pm today", "event"),
            lesson("b", "Kindly confirm attendance for Saturday's cleanup", "ask"),
            lesson("c", "Group meeting moved to Thursday", "confirm"),
        )

    @Test
    fun `the same line again is the teacher's, and a near one is an example`() {
        assertEquals("a", LessonBook.same(taught, "Hackathon briefing at the main hall, 4pm today!")?.lineId)
        assertNull(LessonBook.same(taught, "Hackathon results are out"))
        val near = LessonBook.nearest(taught, "Hackathon briefing at the library 2pm", listOf("event", "fyi"))
        assertEquals(listOf("a"), near.map { it.lineId })
        // A lesson whose kind the line's shape does not allow is not shown.
        assertTrue(LessonBook.nearest(taught, "Hackathon briefing at the library 2pm", listOf("ask", "fyi")).isEmpty())
    }

    @Test
    fun `the same line's lesson is used only within what the rules allow it`() {
        // R0 (2026-10-21): "event" for a line whose shape allows only task/ask/fyi would step past the rules.
        assertNull(MessageMind.sameLesson(taught, "Hackathon briefing at the main hall, 4pm today!", listOf("ask", "fyi")))
        assertEquals("a", MessageMind.sameLesson(taught, "Hackathon briefing at the main hall, 4pm today!", listOf("event", "fyi"))?.lineId)
        // A kind is allowed when its act is: "ask" stands for the act "question".
        assertEquals("b", MessageMind.sameLesson(taught, "Kindly confirm attendance for Saturday's cleanup", MessageMind.ACTS)?.lineId)
        assertNull(MessageMind.sameLesson(taught, "Kindly confirm attendance for Saturday's cleanup", listOf("noise")))
    }

    @Test
    fun `a kind only the Dell gives is never used on the phone`() {
        assertNull(LessonBook.same(taught, "Group meeting moved to Thursday"))
        assertTrue(LessonBook.nearest(taught, "Group meeting moved to Thursday", MessageMind.LABELS).isEmpty())
    }

    @Test
    fun `the model's instructions carry the taught lines after the fixed examples`() {
        val text = MessageMind.system(listOf("event", "fyi"), listOf(taught[0]))
        assertTrue(text.contains("\"Hackathon briefing at the main hall 4pm today\" -> event"))
        assertTrue(text.indexOf("Hackathon briefing") > text.indexOf("Core team sync"))
        assertEquals(MessageMind.system(listOf("event", "fyi")), MessageMind.system(listOf("event", "fyi"), emptyList()))
    }

    @Test
    fun `lessons are kept once per line, and the fetch moves on`() =
        runBlocking {
            val dir = Files.createTempDirectory("lessons").toFile()
            val book = LessonBook(File(dir, "lessons.json"))
            book.add(taught.take(2))
            book.add(listOf(lesson("a", "Hackathon briefing at the main hall 4pm today", "event", at = "2026-10-15T10:00:00+00:00")))
            assertEquals(listOf("b", "a"), book.all().map { it.lineId })
            assertEquals("2026-10-15T10:00:00+00:00", book.since())
            // Read back from the file, as after a restart.
            assertEquals(2, LessonBook(File(dir, "lessons.json")).all().size)
            dir.deleteRecursively()
            Unit
        }

    @Test
    fun `a reading goes to the Dell within its limits`() {
        val m = HeardMessage("m1", "c", "x".repeat(200), "s".repeat(100), "t".repeat(2000), 1_791_500_000_000L, true, "FYI", "")
        val r = MessageMind.toTeacher(m, "event", ZoneId.of("Africa/Nairobi"))
        assertEquals(120, r.conversation.length)
        assertEquals(80, r.sender?.length)
        assertEquals(1200, r.text.length)
        assertTrue(r.at.endsWith("+03:00"))
        assertEquals("event", r.kind)
    }
}
