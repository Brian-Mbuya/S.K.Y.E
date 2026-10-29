package com.jarvis.app.brain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Brian, 2026-10-29: Angie's "be ready kukuwa na hio doh by kesho" was not a task. */
class ChatAsksTest {
    private val thu = LocalDate.of(2026, 10, 29)

    @Test
    fun `an ask with money and a day is a task due that day`() {
        val a = ChatAsks.read("Hardwork really pays sometimes😅😅nimeshapata the 6th person, so be ready kukuwa na hio doh by kesho", "Angie", thu)!!
        assertEquals("Have the money ready for Angie", a.title)
        assertEquals(thu.plusDays(1), a.due)
        assertEquals(LocalDate.of(2026, 11, 2), ChatAsks.read("make sure you pay the rent by monday", "Kev", thu)!!.due)
        assertEquals(thu, ChatAsks.read("usisahau kunitumia pesa leo", "Mum", thu)!!.due)
    }

    @Test
    fun `news, a question, or no day is not`() {
        assertNull(ChatAsks.read("Si I need to know ndio nijipange kipesa😅😅", "Angie", thu))
        assertNull(ChatAsks.read("will you have the money by kesho?", "Angie", thu))
        assertNull(ChatAsks.read("be ready with the money", "Angie", thu))
        assertNull(ChatAsks.read("I paid the rent yesterday", "Kev", thu))
    }
}
