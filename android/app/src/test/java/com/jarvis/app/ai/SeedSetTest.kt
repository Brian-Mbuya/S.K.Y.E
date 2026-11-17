package com.jarvis.app.ai

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The student head's shipped seed (2026-11-15): synthetic labelled lines in the shapes of his chats, so the head
 * trains the first night with no answers of his. The seed must never leak the eval sets: a line that reads the same
 * as one in `shared/evals/messages` would train on what we test on, and the scores would lie.
 */
class SeedSetTest {
    private val seed = File("src/main/assets/head-seed.jsonl").readLines().filter { it.isNotBlank() }
    private val evals = File("../../shared/evals/messages")

    private fun textOf(json: String, key: String) =
        Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(json)!!.groupValues[1].replace("\\\"", "\"")

    @Test
    fun `the seed is big enough and every kind is represented`() {
        assertTrue("only ${seed.size} seed lines", seed.size >= 130)
        val byKind = seed.groupBy { textOf(it, "kind") }
        assertEquals(LabelBook.KINDS.toSet(), byKind.keys)
        byKind.forEach { (k, lines) -> assertTrue("$k has only ${lines.size} lines", lines.size >= 10) }
    }

    @Test
    fun `no seed line repeats, and none reads the same as an eval line`() {
        val texts = seed.map { StudentHead.sameLine(textOf(it, "text")) }
        assertEquals("duplicate seed lines", texts.size, texts.toSet().size)
        val evalTexts =
            listOf("golden.jsonl", "v2.jsonl").flatMap { f ->
                File(evals, f).readLines().filter { it.isNotBlank() }.map { StudentHead.sameLine(textOf(it, "text")) }
            }.toSet()
        val leaked = texts.filter { it in evalTexts }
        assertTrue("seed lines also in the eval sets: $leaked", leaked.isEmpty())
    }
}
