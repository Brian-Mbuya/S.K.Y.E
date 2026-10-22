package com.jarvis.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lessons found by how a line sounds, not only its exact words (roadmap M3, without a download), kept balanced, and his
 * own corrections ahead of the teacher's.
 */
class LessonsByMeaningTest {
    private fun lesson(id: String, text: String, kind: String, source: String = LessonBook.TEACHER) = LessonBook.Lesson(id, "chat", text, "fyi", kind, "2026-10-22T00:00:00", source)

    // A line and the way it comes back reworded or re-spelt; the old word match missed most of them.
    private val pairs =
        listOf(
            "Tutaonana kesho asubuhi" to "tutaonan kesh asbuhi",
            "Uko wapi bro" to "ukowapi brathe",
            "Nitumie notes za 451" to "nitumieni notez zile",
            "Sawaaa tutaongea" to "sawa tutaongeaa",
            "Please send me the assignment pdf" to "pliz sen asignment",
            "Mkutano umeahirishwa hadi kesho" to "mkutano umehairishwa",
        )

    @Test
    fun `a reworded or re-spelt line still finds its lesson, more often than words alone`() {
        val kinds = listOf("event", "ask", "task", "noise", "task", "move")
        val lessons = pairs.mapIndexed { i, (a, _) -> lesson("l$i", a, kinds[i]) }
        val choice = listOf("event", "ask", "task", "noise", "move")
        val bySound = pairs.indices.count { i -> LessonBook.nearest(lessons, pairs[i].second, choice, n = 1).firstOrNull()?.lineId == "l$i" }
        val byWords = pairs.indices.count { i -> lessons.maxByOrNull { LessonBook.likeness(LessonBook.words(pairs[i].second), LessonBook.words(it.text)) }?.takeIf { LessonBook.likeness(LessonBook.words(pairs[i].second), LessonBook.words(it.text)) >= LessonBook.NEAR }?.lineId == "l$i" }
        assertTrue("by sound $bySound of ${pairs.size}, by words $byWords", bySound >= pairs.size - 1 && bySound > byWords)
    }

    @Test
    fun `his own correction outranks the teacher's on the same line`() {
        val teacher = lesson("t", "Si mtu atume ile pdf", "fyi")
        val mine = lesson("y", "Si mtu atume ile pdf", "ask", LessonBook.YOU)
        assertEquals("y", LessonBook.same(listOf(teacher, mine), "Si mtu atume ile pdf")!!.lineId)
        assertEquals("y", LessonBook.nearest(listOf(teacher, mine), "si mtu atume hiyo pdf", listOf("fyi", "ask"), n = 1).single().lineId)
    }

    @Test
    fun `a rare kind is never pushed out by a common one`() {
        val noise = (1..80).map { lesson("n$it", "lol $it", "noise") }
        val move = lesson("m", "434 moved to 2pm", "move")
        val kept = LessonBook.keep(listOf(move) + noise)
        assertTrue(kept.any { it.lineId == "m" })
        assertEquals(LessonBook.PER_KIND, kept.count { it.kind == "noise" })
        // The newest of a kind are the ones kept.
        assertTrue(kept.any { it.lineId == "n80" } && kept.none { it.lineId == "n1" })
    }

    @Test
    fun `his answers become lessons, right as the kind read, wrong as the kind he gave`() {
        val right = LabelBook.Label("a", "Mko na notes", "c", true, "ask", "phone", at = 1, outcome = LabelBook.RIGHT)
        val wrong = LabelBook.Label("b", "Ile pdf ya 451 mtu ako nayo", "c", true, "fyi", "phone", at = 2, outcome = LabelBook.WRONG, correct = "ask")
        val useless = LabelBook.Label("c", "x", "c", true, "event", "phone", at = 3, outcome = LabelBook.NOT_USEFUL)
        val got = LessonBook.fromLabels(listOf(right, wrong, useless))
        assertEquals(listOf("ask", "ask"), got.map { it.kind })
        assertTrue(got.all { it.source == LessonBook.YOU })
    }
}
