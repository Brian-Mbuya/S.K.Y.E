package com.jarvis.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Each card on TASKS says what it is. */
class TaskKindsTest {
    @Test
    fun `a person and a time is a meeting, a due date a deadline, the rest a task`() {
        assertEquals("MEET", TaskKinds.tag("See Maria", "with Maria · Fri 08:00"))
        assertEquals("DUE", TaskKinds.tag("GameDay", "due 14 Nov 14:00"))
        assertEquals("TIMED", TaskKinds.tag("Virtual Debate at 8pm", "Thu 20:00"))
        assertEquals("TASK", TaskKinds.tag("Assist with the project", "Asked in a chat"))
        assertEquals("TASK", TaskKinds.tag("Buy bread", ""))
    }
}
