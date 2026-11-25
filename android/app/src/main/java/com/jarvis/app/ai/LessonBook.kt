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
    data class Lesson(
        val lineId: String,
        val chat: String,
        val text: String,
        val phoneKind: String,
        val kind: String,
        val checkedAt: String,
        /** Who said what it really was: "teacher" (the P4) or "you" (his own correction, roadmap M3: his beat the P4's). */
        val source: String = TEACHER,
    )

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

    /** Lessons fetched from the Dell: one per line, kept balanced ([keep]). */
    suspend fun add(got: List<Lesson>, seenUpTo: String? = null) =
        lock.withLock {
            val b = read()
            // The bookmark moves past everything fetched, kept or not (2026-11-25: a first batch of 100 low-confidence
            // lessons was all set aside, the bookmark never moved, and the same 100 came back every fetch — 0 lessons kept).
            val newest = (got.map { it.checkedAt } + listOfNotNull(seenUpTo)).maxOrNull() ?: return@withLock
            val merged = keep(b.lessons.filterNot { old -> got.any { it.lineId == old.lineId } } + got)
            write(Book(merged, if (b.since == null || newest > b.since) newest else b.since))
        }

    companion object {
        const val KEEP = 300

        /** At most this many lessons of one kind (roadmap M3): a rare kind is never pushed out by a common one. */
        const val PER_KIND = 40

        const val TEACHER = "teacher"
        const val YOU = "you"

        /** How alike two lines must be for a lesson to be shown as an example. */
        const val NEAR = 0.25

        /** As alike as this, it is the same line again (a repost, a forward): the teacher's kind, no model. */
        const val SAME = 0.85

        /** His own corrections count this much nearer than the teacher's when lessons are ranked. */
        const val YOURS_BOOST = 0.1

        private val WORD = Regex("""[\p{L}\p{N}]+""")

        fun words(text: String): Set<String> = WORD.findAll(MessageText.normalize(text).lowercase(Locale.ROOT)).map { it.value }.filter { it.length > 1 }.toSet()

        fun likeness(a: Set<String>, b: Set<String>): Double = if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size

        /**
         * A line by its sounds, not its spelling (roadmap M3 without a download: EmbeddingGemma waits for his OK). Lowercase,
         * letters run together cut to two ("sawaaa" → "saw"… "sawaa"), then every three-letter piece of every word with its
         * edges marked, counted. "Tuonane kesho" and "tutaonana kesho" share most of theirs; their words share one.
         */
        fun grams(text: String): Map<String, Int> {
            val out = HashMap<String, Int>()
            for (w in words(text)) {
                val s = "<" + w.replace(Regex("""(\p{L})\1{2,}"""), "$1$1") + ">"
                for (i in 0..s.length - 3) out.merge(s.substring(i, i + 3), 1, Int::plus)
            }
            return out
        }

        /** Cosine of two [grams] counts. */
        fun cosine(a: Map<String, Int>, b: Map<String, Int>): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val dot = a.entries.sumOf { (k, v) -> v.toDouble() * (b[k] ?: 0) }
            val na = Math.sqrt(a.values.sumOf { it.toDouble() * it })
            val nb = Math.sqrt(b.values.sumOf { it.toDouble() * it })
            return dot / (na * nb)
        }

        /** How alike two lines are: the better of shared words and shared sounds (sounds count a little less). */
        fun alike(a: String, b: String): Double = maxOf(likeness(words(a), words(b)), 0.9 * cosine(grams(a), grams(b)))

        private fun usable(l: Lesson) = l.kind in MessageMind.LABELS

        /** The lesson for this very line, if the P4 has read it (or one all but the same) before; his own word first. */
        fun same(lessons: List<Lesson>, text: String): Lesson? {
            val w = words(text)
            return lessons.filter(::usable).map { it to likeness(w, words(it.text)) }.filter { it.second >= SAME }
                .maxWithOrNull(compareBy({ it.second + if (it.first.source == YOU) YOURS_BOOST else 0.0 }))?.first
        }

        /** Up to [n] lessons most like [text] whose kind is one of [choice], the closest first; his own count a little nearer. */
        fun nearest(lessons: List<Lesson>, text: String, choice: List<String>, n: Int = 3): List<Lesson> =
            lessons.filter { usable(it) && it.kind in choice }
                .map { it to alike(text, it.text) }
                .filter { it.second >= NEAR }
                .sortedByDescending { it.second + if (it.first.source == YOU) YOURS_BOOST else 0.0 }
                .take(n).map { it.first }

        /** The lessons kept: the newest [PER_KIND] of each kind (his own kept before the teacher's), at most [KEEP] in all. */
        fun keep(lessons: List<Lesson>): List<Lesson> {
            val kept =
                lessons.groupBy { it.kind }.values.flatMap { group ->
                    val yours = group.filter { it.source == YOU }.takeLast(PER_KIND)
                    yours + group.filter { it.source != YOU }.takeLast((PER_KIND - yours.size).coerceAtLeast(0))
                }.toSet()
            return lessons.filter { it in kept }.takeLast(KEEP)
        }

        /**
         * His own answers on readings as lessons (roadmap M3: "your corrections beat teacher-only lessons"): a reading he
         * called wrong and said what it was, or one he called right.
         */
        fun fromLabels(labels: List<LabelBook.Label>): List<Lesson> =
            labels.mapNotNull { l ->
                val kind =
                    when (l.verdict) {
                        LabelBook.WRONG -> l.correct
                        LabelBook.RIGHT -> l.kind
                        else -> null
                    } ?: return@mapNotNull null
                Lesson("label:${l.messageId}", l.chat, l.text, l.kind, kind, l.at.toString(), YOU)
            }
    }
}
