package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The student head (roadmap M4): trained on the phone from his answers, the same answers giving the same head. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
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
    fun `lines that read the same are one line, on one side of the split`() {
        val a = LabelBook.Label("a", "Uko wapi bro??", "c", false, "ask", "phone", at = 1, outcome = LabelBook.RIGHT)
        val b = LabelBook.Label("b", "uko wapi bro", "c", false, "fyi", "phone", at = 2, outcome = LabelBook.WRONG, correct = "ask")
        val ex = StudentHead.examples(listOf(a, b))
        // Kept once, his newest answer on it.
        assertEquals(listOf("b"), ex.map { it.id })
        assertEquals(StudentHead.heldOut(a.text), StudentHead.heldOut(b.text))
    }

    @Test
    fun `the head is scored against the model on the same held-out answers`() {
        // Every reading here was the model's and he called it right, so the model has every held-out line.
        val head = StudentHead.train(StudentHead.examples(labels), 1)!!
        assertEquals(head.manifest.heldOut, head.manifest.modelRight)
        assertEquals(head.manifest.heldOut, head.manifest.perKind.values.sumOf { it[0] })
        assertFalse(StudentHead.beatsModel(head.manifest))
    }

    @Test
    fun `beating the model needs enough answers, more right, and no kind lost`() {
        fun m(n: Int, head: Int, model: Int, perKind: Map<String, List<Int>> = emptyMap()) = StudentHead.Manifest("t", 0, n, "f", n, head, model, perKind)
        assertFalse(StudentHead.beatsModel(m(20, 19, 10)))
        assertFalse(StudentHead.beatsModel(m(40, 30, 30)))
        assertTrue(StudentHead.beatsModel(m(40, 33, 30, mapOf("ask" to listOf(20, 18, 15), "move" to listOf(20, 15, 15)))))
        assertFalse(StudentHead.beatsModel(m(40, 33, 30, mapOf("ask" to listOf(20, 20, 13), "move" to listOf(20, 13, 17)))))
    }

    @Test
    fun `something else asks again with every kind, and doesn't-apply teaches nothing`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val now = java.time.ZonedDateTime.of(2026, 10, 22, 10, 0, 0, 0, java.time.ZoneId.of("Africa/Nairobi"))
        HeadAsks.note(context, HeadAsks.Disagreement("m1", "Ile pdf ya 451 mtu ako nayo", "fyi", "noise", now.toInstant().toEpochMilli()))
        val first = HeadAsks.next(context, now)!!
        assertEquals(listOf("Just news", "Noise", HeadAsks.ELSE), first.options)
        val again = HeadAsks.answered(context, first.id, HeadAsks.ELSE, now)!!
        assertTrue(again.again)
        assertNull(again.outcome)
        val second = HeadAsks.next(context, now)!!
        assertEquals(HeadAsks.WORDS.values.toList(), second.options)
        val a = HeadAsks.answered(context, second.id, "A question to me", now)!!
        assertEquals(LabelBook.WRONG, a.outcome)
        assertEquals("ask", a.correct)
        assertNull(HeadAsks.next(context, now))
        // "Doesn't apply" closes it with no label.
        HeadAsks.note(context, HeadAsks.Disagreement("m2", "x", "fyi", "noise", now.toInstant().toEpochMilli()))
        val q = HeadAsks.next(context, now)!!
        assertNull(HeadAsks.answered(context, q.id, com.jarvis.app.brain.Questions.NONE, now)!!.outcome)
    }

    @Test
    fun `features see the rules' cues`() {
        val f = StudentHead.features("COSC 434 moved to 2pm?", group = true)
        assertTrue(f.isNotEmpty())
        assertTrue(f.values.all { it > 0 })
    }

    @Test
    fun `the seed trains a head with none of his answers, and his answers outrank it`() {
        val seed = labels.map { StudentHead.Example("seed:${it.messageId}", it.text, it.group, it.kind) }
        val head = StudentHead.train(emptyList(), 1, seed)!!
        assertEquals(seed.size, head.manifest.seeded)
        assertEquals(0, head.manifest.labels)
        assertEquals(0, head.manifest.heldOut)
        assertTrue(head.manifest.seedHeldOut > 0)
    }

    @Test
    fun `the head overrides only once proven on seed lines it never saw, and on his answers when he has enough`() {
        fun m(seedHeld: Int, seedRight: Int, held: Int = 0, right: Int = 0, model: Int = 0) =
            StudentHead.Manifest("t", 0, held, "f", held, right, model, seeded = 100, seedHeldOut = seedHeld, seedRight = seedRight)
        assertFalse(StudentHead.mayOverride(m(10, 10)))
        assertFalse(StudentHead.mayOverride(m(24, 14)))
        assertTrue(StudentHead.mayOverride(m(24, 21)))
        // With 30+ answers of his, the seed proof is not enough: it must beat the model on them.
        assertFalse(StudentHead.mayOverride(m(24, 24, held = 40, right = 30, model = 35)))
        assertTrue(StudentHead.mayOverride(m(24, 24, held = 40, right = 36, model = 30)))
    }

    @Test
    fun `an unproven head never overrides the model`() {
        val head = StudentHead.train(StudentHead.examples(labels), 1)!!
        assertFalse(StudentHead.mayOverride(head.manifest))
        assertNull(StudentHead.overrides(head, "Brian uko wapi sasa?", group = false, modelKind = "fyi"))
        assertNull(StudentHead.overrides(null, "x", group = true, modelKind = "fyi"))
    }
}
