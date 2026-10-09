package com.jarvis.app.notifications

import com.jarvis.app.data.local.ReminderEventEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** 2026-10-09: one line saved six times; moving it moved one copy and five still rang at the old time. */
class ReminderDedupeTest {
    private val fri1330 = 1_791_548_200_000L

    private fun row(id: String, title: String, at: Long = fri1330) = ReminderEventEntity(id, id.hashCode(), "reminder", "reminders", at, title, "Reminder", true, "jarvis://today")

    @Test
    fun `copies on the Dell go, the first stays, and the local copy is not a copy of the Dell's`() {
        val rows =
            listOf(
                row("reminder:a1:1", "Game with the boys"),
                row("reminder:b2:1", "Game with the boys", fri1330 + 20_000),
                row("reminder:c3:1", "game with the boys"),
                row("local:x", "Game with the boys"),
                row("reminder:d4:1", "Game with the boys", fri1330 + 60 * 60_000L),
            )
        assertEquals(listOf("reminder:b2:1", "reminder:c3:1"), ReminderDedupe.extras(rows).map { it.id }.sorted())
    }

    @Test
    fun `a line the old parser broke goes, a real possessive stays`() {
        val rows = listOf(row("reminder:j:1", "move 's game that's at to today"), row("reminder:k:1", "Pick up Kevin's charger"))
        assertEquals(listOf("reminder:j:1"), ReminderDedupe.extras(rows).map { it.id })
    }
}
