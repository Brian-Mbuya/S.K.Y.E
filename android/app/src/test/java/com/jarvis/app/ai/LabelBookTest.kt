package com.jarvis.app.ai

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** His corrections of what the models read (dual brain M4, 2026-10-09; v2, roadmap M1, 2026-10-22). */
class LabelBookTest {
    // The book drops readings over a week old by the clock, so the on-disk tests run at the real time.
    private val now = System.currentTimeMillis()
    private val week = 7L * 24 * 60 * 60_000L

    private fun pending(msg: String, kind: String = "task", at: Long = now, changeId: Long? = null) =
        LabelBook.Pending(changeId, msg, "Yes", "Otieno", false, kind, "phone", at, before = "Should we take the bigger package?", choices = MessageMind.ACTS, taxonomy = "acts-v1", prompt = "acts-2026-10-21", model = "gemma-4-E2B-it", teacher = "noise")

    @Test
    fun `a wrong reading keeps the kind it really was and everything the model saw`() {
        val (left, labels) = LabelBook.settle(listOf(pending("m1"), pending("m2")), emptyList(), "m1", LabelBook.WRONG, "noise", null, LabelBook.SOURCE_LINE, now)
        assertEquals(listOf("m2"), left.map { it.messageId })
        val l = labels.single()
        assertEquals(LabelBook.WRONG, l.verdict)
        assertEquals("task", l.kind)
        assertEquals("noise", l.correct)
        assertEquals("Should we take the bigger package?", l.before)
        assertEquals(MessageMind.ACTS, l.choices)
        assertEquals("acts-2026-10-21", l.prompt)
        assertEquals("gemma-4-E2B-it", l.model)
        assertEquals("noise", l.teacher)
        assertFalse(l.group)
    }

    @Test
    fun `an ignored card is not useful, never wrong, and a changed mind replaces the label`() {
        val (_, ignored) = LabelBook.settle(listOf(pending("m1", "event", changeId = 7)), emptyList(), "m1", LabelBook.NOT_USEFUL, null, null, LabelBook.SOURCE_CARD, now)
        assertEquals(LabelBook.NOT_USEFUL, ignored.single().verdict)
        assertNull(ignored.single().correct)
        // Later he says on the line itself that it was right after all.
        val (_, again) = LabelBook.settle(emptyList(), ignored, "m1", LabelBook.RIGHT, null, null, LabelBook.SOURCE_LINE, now + 1)
        assertEquals(listOf(LabelBook.RIGHT), again.map { it.verdict })
        // A kind outside the taxonomy is not kept as the correct one.
        val (_, odd) = LabelBook.settle(listOf(pending("m3")), emptyList(), "m3", LabelBook.WRONG, "banana", null, LabelBook.SOURCE_LINE, now)
        assertNull(odd.single().correct)
    }

    @Test
    fun `nobody answered for a week is no label, and an unknown line changes nothing`() {
        val (left, labels) = LabelBook.settle(listOf(pending("m1", at = now - week - 1)), emptyList(), "m9", LabelBook.RIGHT, null, null, LabelBook.SOURCE_LINE, now)
        assertTrue(left.isEmpty())
        assertTrue(labels.isEmpty())
    }

    @Test
    fun `one reading waits per line, a card made later keeps the reading's context`() {
        val first = LabelBook.waiting(emptyList(), pending("m1"), now)
        val withCard = LabelBook.waiting(first, LabelBook.Pending(9, "m1", "Yes", "Otieno", false, "task", "phone", now), now)
        assertEquals(1, withCard.size)
        assertEquals(9L, withCard.single().changeId)
        assertEquals("Should we take the bigger package?", withCard.single().before)
    }

    @Test
    fun `the book on disk - every reading, a card, a line, and not a task`() = runBlocking {
        val file = Files.createTempDirectory("labels").resolve("labels.json").toFile()
        val book = LabelBook(file)
        book.reading(pending("m1"))
        book.reading(pending("m2", "event", changeId = 4))
        book.reading(pending("m3"))
        book.madeTask("m3", "Upgrade the package — Otieno")
        assertTrue(book.answer("m1", LabelBook.WRONG, "noise"))
        book.decided(4, accepted = false, nowMs = now)
        assertTrue(book.notATask("upgrade the package - Otieno"))
        assertFalse(book.answer("nope", LabelBook.RIGHT))
        val byId = book.labels().associateBy { it.messageId }
        assertEquals("noise", byId.getValue("m1").correct)
        assertEquals(LabelBook.NOT_USEFUL, byId.getValue("m2").verdict)
        assertEquals("task", byId.getValue("m3").notKind)
        assertEquals(LabelBook.SOURCE_TASK, byId.getValue("m3").source)
        assertEquals(0, book.waitingCount())
        // labels.json holds the corrected kind and its context (the M1 gate reads this on the phone).
        val stored = Json.parseToJsonElement(file.readText()).jsonObject.getValue("labels").jsonArray.first { it.jsonObject.getValue("messageId").jsonPrimitive.content == "m1" }.jsonObject
        assertEquals("noise", stored.getValue("correct").jsonPrimitive.content)
        assertEquals("Should we take the bigger package?", stored.getValue("before").jsonPrimitive.content)
    }

    @Test
    fun `only the Dell's own readings go back to it, and none while it may not read his messages`() = runBlocking {
        val book = LabelBook(Files.createTempDirectory("labels").resolve("labels.json").toFile())
        book.reading(pending("d1").copy(readBy = "dell:qwen3"))
        book.reading(pending("d2").copy(readBy = "dell:qwen3"))
        book.reading(pending("p1"))
        book.answer("d1", LabelBook.RIGHT)
        book.answer("d2", LabelBook.WRONG, "ask")
        book.answer("p1", LabelBook.RIGHT)
        assertEquals(listOf("d1"), book.dellBound(dellMayRead = true).map { it.messageId })
        assertTrue(book.dellBound(dellMayRead = false).isEmpty())
    }

    @Test
    fun `a v1 file still reads, accepted as right and ignored as not useful`() = runBlocking {
        val file = Files.createTempDirectory("labels").resolve("labels.json").toFile()
        file.writeText(
            """{"pending":[{"changeId":3,"messageId":"m0","text":"434 lec","chat":"EB1","group":true,"kind":"move","readBy":"dell","at":$now}],
               "labels":[{"messageId":"a","text":"x","chat":"c","group":true,"kind":"move","readBy":"dell","accepted":true,"at":$now},
                         {"messageId":"b","text":"y","chat":"c","group":true,"kind":"event","readBy":"dell","accepted":false,"at":$now}]}""",
        )
        val book = LabelBook(file)
        assertEquals(listOf(LabelBook.RIGHT, LabelBook.NOT_USEFUL), book.labels().map { it.verdict })
        book.decided(3, accepted = true, nowMs = now)
        assertEquals(LabelBook.RIGHT, book.labels().last().verdict)
    }
}
