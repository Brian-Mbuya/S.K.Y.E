package com.jarvis.app.capture

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "472 is on tomorrow" (2026-10-19): his own "it's off" taken back, by unit and day. */
class ClassOnTest {
    private val mon = LocalDate.of(2026, 10, 19)

    @Test
    fun `a class said to be on after all`() {
        assertEquals(Edits.Edit.ClassOn("472", mon.plusDays(1)), Edits.parse("472 is on tomorrow", mon))
        assertEquals(Edits.Edit.ClassOn("COSC 472", mon.plusDays(1)), Edits.parse("COSC 472 is still on tomorrow", mon))
        assertEquals(Edits.Edit.ClassOn("COSC 472", mon), Edits.parse("cosc472 is on after all", mon))
        assertEquals(Edits.Edit.ClassOn("472", mon.plusDays(1)), Edits.parse("the 472 class is happening tuesday", mon))
    }

    @Test
    fun `other lines with a unit and 'on' are not this`() {
        assertNull(Edits.parse("COSC 472 assignment on Monday", mon)?.takeIf { it is Edits.Edit.ClassOn })
        assertNull(Edits.parse("skip 472 tomorrow", mon)?.takeIf { it is Edits.Edit.ClassOn })
    }
}
