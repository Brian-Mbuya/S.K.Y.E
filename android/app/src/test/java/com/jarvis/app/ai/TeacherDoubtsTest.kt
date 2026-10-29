package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Test

/** The P4 checking tasks the phone made from messages (2026-10-19): a doubt is a card, never a deletion. */
class TeacherDoubtsTest {
    private fun lesson(id: String, phone: String, kind: String) = LessonBook.Lesson(id, "EB1/CS/23", "guys the notes are on the portal", phone, kind, "2026-10-19T20:00:00+00:00")

    private val made = mapOf("m1" to listOf("Read the notes on the portal"), "m2" to listOf("Submit lab 3"), "m3" to listOf("Call Kevin"))

    @Test
    fun `a task the P4 reads as information is a doubt, while its task is open and he has not answered`() {
        val lessons = listOf(lesson("m1", "task", "fyi"), lesson("m2", "task", "event"), lesson("m3", "task", "noise"), lesson("m4", "event", "fyi"))
        val open = setOf("read the notes on the portal", "Call Kevin")
        val d = TeacherDoubts.doubts(lessons, { made[it].orEmpty() }, { it == "m3" }, open)
        // m2: the P4 read it as an event, not "nothing to do"; m3: answered; m4: not a task the phone made.
        assertEquals(listOf("m1"), d.map { it.lineId })
        assertEquals(listOf("Read the notes on the portal"), d.single().tasks)
        // The task already done or deleted: nothing to ask.
        assertEquals(0, TeacherDoubts.doubts(lessons, { made[it].orEmpty() }, { false }, emptySet()).size)
    }
}
