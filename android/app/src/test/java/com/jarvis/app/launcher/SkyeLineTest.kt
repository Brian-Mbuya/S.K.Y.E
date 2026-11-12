package com.jarvis.app.launcher

import org.junit.Assert.assertEquals
import org.junit.Test

/** Words selected in another app reach Skye's bar as one line he can read before he sends it. */
class SkyeLineTest {
    @Test
    fun `a selection with line breaks becomes one line`() {
        assertEquals("Cosc 434 CAT Friday 2pm SRP R301", SkyeLineActivity.oneLine("Cosc 434 CAT\nFriday   2pm\r\n SRP R301 "))
    }

    @Test
    fun `nothing selected is an empty bar`() {
        assertEquals("", SkyeLineActivity.oneLine(null))
        assertEquals("", SkyeLineActivity.oneLine("  \n "))
    }

    @Test
    fun `a whole page selected is cut, never refused`() {
        assertEquals(SkyeLineActivity.MAX_CHARS, SkyeLineActivity.oneLine("word ".repeat(500)).length)
    }
}
