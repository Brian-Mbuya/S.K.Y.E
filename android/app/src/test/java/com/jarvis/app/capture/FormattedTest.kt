package com.jarvis.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/** Brian, 2026-10-29: "format it output properly". */
class FormattedTest {
    @Test
    fun `bullets, bold and long runs`() {
        assertEquals("•  COSC 451 at 07:00\n•  Gym 17:00", formatted("- COSC 451 at 07:00\n- Gym 17:00").text)
        val b = formatted("You have **KSh 119** left.")
        assertEquals("You have KSh 119 left.", b.text)
        assertEquals(1, b.spanStyles.size)
        val long = "First this happens today at the library with the group. Then the second thing is that you should take an umbrella for the rain. Last, call mum."
        assertEquals(3, formatted(long).text.lines().size)
    }

    @Test
    fun `a caret line is a muted note under the line above, its mark dropped`() {
        val f = formatted("- **M-Pesa tills join KRA push**\n^ TechTrendsKE · your chats talk about M-Pesa")
        assertEquals("•  M-Pesa tills join KRA push\nTechTrendsKE · your chats talk about M-Pesa", f.text)
        assertEquals(2, f.spanStyles.size)
    }
}
