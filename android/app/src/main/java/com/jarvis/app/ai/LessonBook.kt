package com.jarvis.app.ai

import com.jarvis.app.brain.MessageText
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the P4 taught the phone's model (2026-10-15, Brian: "the p4 becomes the teacher for the local model").
 * The phone's model labels a line and the reading goes to the Dell; the P4 reads the same line with its own
 * checked reader, and where its backed reading names another kind, the line is a lesson. The phone fetches
 * the lessons here and [MessageMind] uses them two ways: the same line again is read the teacher's way with no
 * model, and a similar line is shown to the model with the nearest lessons as examples. The model's weights
 * are never retrained; a lesson is an example in its prompt.
 *
 * A JSON file (no Room migration), the newest [KEEP] lessons. Only kinds the phone's model can give are used:
 * "confirm" is the Dell's alone (the phone's rules read confirmations).
 */
class LessonBook(private val file: File) {
    @Serializable
    data class Lesson(val lineId: String, val chat: String, val text: String, val phoneKind: String, val kind: String, val checkedAt: String)

    @Serializable
    private data class Book(val lessons: List<Lesson> = emptyList(), val since: String? = null)

    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Volatile private var cache: Book? = null

    private suspend fun read(): Book =
        cache ?: withContext(Dispatchers.IO) { runCatching { if (file.exists()) json.decodeFromString(Book.serializer(), file.readText()) else Book() }.getOrDefault(Book()) }.also { cache = it }

    private suspend fun write(b: Book) {
        cache = b
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(json.encodeToString(Book.serializer(), b))
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }
    }

    suspend fun all(): List<Lesson> = lock.withLock { read().lessons }

    /** The newest lesson's check time, for the next fetch. */
    suspend fun since(): String? = lock.withLock { read().since }

    /** Lessons fetched from the Dell: one per line, the newest [KEEP]. */
    suspend fun add(got: List<Lesson>) =
        lock.withLock {
            if (got.isEmpty()) return@withLock
            val b = read()
            val merged = (b.lessons.filterNot { old -> got.any { it.lineId == old.lineId } } + got).takeLast(KEEP)
            write(Book(merged, got.maxOf { it.checkedAt }.let { n -> if (b.since == null || n > b.since) n else b.since }))
        }

    companion object {
        const val KEEP = 300

        /** How alike two lines must be for a lesson to be shown as an example. */
        const val NEAR = 0.25

        /** As alike as this, it is the same line again (a repost, a forward): the teacher's kind, no model. */
        const val SAME = 0.85

        private val WORD = Regex("""[\p{L}\p{N}]+""")

        fun words(text: String): Set<String> = WORD.findAll(MessageText.normalize(text).lowercase(Locale.ROOT)).map { it.value }.filter { it.length > 1 }.toSet()

        fun likeness(a: Set<String>, b: Set<String>): Double = if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size

        private fun usable(l: Lesson) = l.kind in MessageMind.LABELS

        /** The lesson for this very line, if the P4 has read it (or one all but the same) before. */
        fun same(lessons: List<Lesson>, text: String): Lesson? {
            val w = words(text)
            return lessons.filter(::usable).map { it to likeness(w, words(it.text)) }.filter { it.second >= SAME }.maxByOrNull { it.second }?.first
        }

        /** Up to [n] lessons most like [text] whose kind is one of [choice], the closest first. */
        fun nearest(lessons: List<Lesson>, text: String, choice: List<String>, n: Int = 3): List<Lesson> {
            val w = words(text)
            return lessons.filter { usable(it) && it.kind in choice }.map { it to likeness(w, words(it.text)) }.filter { it.second >= NEAR }
                .sortedByDescending { it.second }.take(n).map { it.first }
        }
    }
}
