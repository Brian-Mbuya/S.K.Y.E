package com.jarvis.app.notifications

import com.jarvis.app.data.local.ReminderEventEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** The one reminder removed once (2026-11-04), and nothing else he set. */
class WrongDeadlineTest {
    private fun row(id: String, title: String) = ReminderEventEntity(id, id.hashCode(), "reminder", "reminders", 0L, title, "", true, "")

    @Test
    fun `only the local reminder with exactly that title`() {
        val rows =
            listOf(
                row("local:a", "Deadline by 19:00"),
                row("local:b", "COSC 435 deadline by 19:00"),
                row("local:c", "Deadline by 19:00 for the form"),
                row("reminder:9:1", "Deadline by 19:00"),
            )
        assertEquals(listOf("local:a"), LocalReminders.titled(rows, "Deadline by 19:00").map { it.id })
    }
}
