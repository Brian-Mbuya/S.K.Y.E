package com.jarvis.app.launcher

import com.jarvis.app.ui.EditKind
import com.jarvis.app.ui.Row
import com.jarvis.app.ui.blockKey
import com.jarvis.app.ui.editKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-10-09: "put something small, like a reveal menu that shows all the commands", and "move" shows what moves. */
class CommandMenuTest {
    private fun row(id: String, fixed: Boolean = true, routine: Boolean = false, reminderId: String? = null, taskId: String? = null, classId: String? = null) =
        Row(id = id, time = "15:00", title = "x", meta = "", pill = "", fixed = fixed, at = null, routine = routine, reminderId = reminderId, taskId = taskId, classId = classId)

    @Test
    fun `the menu and the move list open on their words only`() {
        assertTrue(CommandMenu.isMenu("/"))
        assertTrue(CommandMenu.isMenu(" ? "))
        assertTrue(CommandMenu.isMoveOnly("move"))
        assertTrue(CommandMenu.isMoveOnly("Move something"))
        assertTrue(CommandMenu.isMoveOnly("edit a reminder"))
        assertFalse(CommandMenu.isMoveOnly("move the game to 4pm"))
        assertFalse(CommandMenu.isMoveOnly("movies"))
        assertTrue(CommandMenu.ITEMS.size >= 12)
    }

    @Test
    fun `what opens in the edit sheet - reminders, tasks, blocks that move, never sleep or a class`() {
        assertEquals(EditKind.REMINDER, row("REMINDER:r1:1", reminderId = "r1").editKind())
        assertEquals(EditKind.TASK, row("t1", fixed = false, taskId = "t1").editKind())
        assertEquals(EditKind.BLOCK, row("ROUTINE:revision:1791", routine = true).editKind())
        assertEquals(EditKind.BLOCK, row("ROUTINE:pick:gym:gym:1791", routine = true).editKind())
        assertEquals("pick:gym:gym", row("ROUTINE:pick:gym:gym:1791", routine = true).blockKey())
        assertNull(row("ROUTINE:sleep:1791", routine = true).editKind())
        assertNull(row("CLASS:COSC 451:1791", classId = "class:COSC 451:2026-10-09").editKind())
        assertNull(row("suggest:gym:x", fixed = false).editKind())
    }
}
