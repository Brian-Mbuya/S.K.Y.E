package com.jarvis.app.capture

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Delete the Chuka Fits reminder" (2026-10-19): one reminder by its words, never a sweep, never a task. */
class DeleteReminderTest {
    private val today = LocalDate.of(2026, 10, 19)

    @Test
    fun `a reminder is deleted by its words`() {
        assertEquals(Edits.Edit.DeleteReminder("chuka fits"), Edits.parse("Delete the Chuka Fits reminder", today))
        assertEquals(Edits.Edit.DeleteReminder("laundry"), Edits.parse("remove reminder for laundry", today))
        assertEquals(Edits.Edit.DeleteReminder("pambo city pop-up"), Edits.parse("cancel my pambo city pop-up reminder.", today))
    }

    @Test
    fun `a task, a sweep and an alarm are not reminder deletes`() {
        assertEquals(Edits.Edit.DeleteTask("laundry"), Edits.parse("delete task laundry", today))
        assertNull(Edits.parse("delete all my reminders", today))
        assertEquals(false, Edits.parse("cancel my 6am alarm", today) is Edits.Edit.DeleteReminder)
    }

    /** 2026-10-28: "delete no classes" went to the message reader and came back as two class cancellations. */
    @Test
    fun `delete with any name is an edit, never read as a message`() {
        assertEquals(Edits.Edit.DeleteReminder("no classes"), Edits.parse("delete no classes", today))
        assertEquals(Edits.Edit.DeleteReminder("buy milk"), Edits.parse("remove buy milk", today))
    }
}
