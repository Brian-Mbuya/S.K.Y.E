package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The student head (roadmap M4): trained on the phone from his answers, the same answers giving the same head. */
class StudentHeadTest {
    private val asks = listOf("Brian uko wapi?", "Mko na notes za 451?", "Can you send the pdf?", "Brian umefika?", "Nani ako na ile assignment?", "Uko class?", "Unakuja kesho?", "Brian, are you joining the call?")
    private val noise = listOf("lol", "😂😂", "Haha sawa", "Morning guys", "🔥🔥🔥", "Asante", "ok", "Kweli kabisa")
    private val events = listOf("Rotaract meeting tonight 7pm at BSR 302", "GDG session tomorrow 8:30pm on google meet", "Fellowship Wednesday 7pm", "Hackathon Saturday 9am at SGT1")
    private val fyi = listOf("The results are out on the portal", "Library closes at 5 today", "The strike is over, classes resume", "New timetable posted")

    private fun label(id: Int, text: String, kind: String, group: Boolean = true) =
        LabelBook.Label("m$id", text, "chat", group, kind, "phone", at = id.toLong(), outcome = LabelBook.RIGHT)

    private val labels by lazy {
        var i = 0
        asks.map { label(i++, it, "ask", group = false) } + noise.map { label(i++, it, "noise") } + events.map { label(i++, it, "event") } + fyi.map { label(i++, it, "fyi") }
    }

    @Test
    fun `too few answers make no head`() {
        assertNull(StudentHead.train(StudentHead.examples(labels.take(10)), 0))
    }

    @Test
    fun `a head learns his kinds and reads new lines with them`() {
        val head = StudentHead.train(StudentHead.examples(labels), 1)!!
        assertEquals(listOf("ask", "event", "fyi", "noise"), head.kinds)
        assertEquals("ask", StudentHead.predict(head, "Brian uko wapi sasa?", group = false)!!.first)
        assertEquals("noise", StudentHead.predict(head, "hahaha 😂", group = true)!!.first)
        assertEquals("event", StudentHead.predict(head, "Rotaract fellowship tonight 7pm at BSR 302", group = true)!!.first)
        // The same answers give the same head (a fingerprint of the data, and the same weights).
        val again = StudentHead.train(StudentHead.examples(labels), 2)!!
        assertEquals(head.manifest.fingerprint, again.manifest.fingerprint)
        assertEquals(head.weights, again.weights)
    }

    @Test
    fun `only his answers that say a kind train it, and corrections train as the kind he gave`() {
        val wrong = LabelBook.Label("x", "Ile pdf ya 451 mtu ako nayo", "c", true, "fyi", "phone", at = 9, outcome = LabelBook.WRONG, correct = "ask")
        val useless = LabelBook.Label("y", "z", "c", true, "event", "phone", at = 9, outcome = LabelBook.NOT_USEFUL)
        val notTask = LabelBook.Label("z", "z", "c", true, "task", "phone", at = 9, outcome = LabelBook.WRONG, notKind = "task")
        assertEquals(listOf("ask"), StudentHead.examples(listOf(wrong, useless, notTask)).map { it.kind })
    }

    @Test
    fun `features see the rules' cues`() {
        val f = StudentHead.features("COSC 434 moved to 2pm?", group = true)
        assertTrue(f.isNotEmpty())
        assertTrue(f.values.all { it > 0 })
    }
}
