package com.jarvis.app.notifications

import com.jarvis.app.data.local.ReminderDao
import com.jarvis.app.data.local.ReminderEventEntity

/**
 * Reminders that should not be there (2026-10-09). One line typed into the drawer was saved six times
 * in a third of a second (the Enter key arrived repeatedly before the first save cleared the field), so
 * moving "the game" moved one copy and five still rang at the old time. Copies are the same words at the
 * same minute — the first (by id) stays, the rest go, on the phone and the Dell. A local copy and the
 * Dell's copy of one reminder are not copies of each other: [ReminderDao.replaceWindow] already lets the
 * local row give way to the Dell's, so each side is checked on its own. Also gone: a title the old parser
 * broke, a possessive left without its word ("move 's game that's at to today").
 */
object ReminderDedupe {
    private val BROKEN = Regex("""(^|\s)'s\b""")

    fun extras(rows: List<ReminderEventEntity>): List<ReminderEventEntity> {
        val reminders = rows.filter { it.kind == "reminder" }
        // Same words, rung within a minute of the one kept: a copy (a minute boundary between them changes nothing).
        val copies =
            reminders
                .groupBy { it.id.startsWith(ReminderDao.LOCAL_PREFIX) to LocalReminders.displayTitle(it.title).lowercase().trim() }
                .values
                .flatMap { same ->
                    var kept: ReminderEventEntity? = null
                    same.sortedWith(compareBy({ it.fireAt }, { it.id })).filter { r ->
                        val k = kept
                        if (k != null && r.fireAt - k.fireAt < 60_000L) true else { kept = r; false }
                    }
                }
        val broken = reminders.filter { BROKEN.containsMatchIn(it.title) }
        return (copies + broken).distinctBy { it.id }
    }
}
