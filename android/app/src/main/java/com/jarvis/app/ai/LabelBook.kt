package com.jarvis.app.ai

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Labels he gave without being asked (dual brain M4, 2026-10-09: "better phone model, data first").
 * A model's reading of a message becomes a proposal card; his Accept or Ignore on that card says whether
 * the reading was right. That answer is the label a better phone model is trained and judged on — so it
 * is kept, with the line and who read it, here on the phone. Nothing here leaves the phone, and none of
 * it goes in the repository (the golden set stays synthetic).
 *
 * A reading waits as [Pending] under its proposal's id until he answers; a pending one older than
 * [PENDING_MS] is dropped (an unanswered card is no label).
 */
class LabelBook(private val file: File) {
    @Serializable
    data class Pending(val changeId: Long, val messageId: String, val text: String, val chat: String, val group: Boolean, val kind: String, val readBy: String, val at: Long)

    @Serializable
    data class Label(
        val messageId: String,
        val text: String,
        val chat: String,
        val group: Boolean,
        /** The kind the model gave. */
        val kind: String,
        /** "dell:<model string>" or "phone" — who read it. */
        val readBy: String,
        /** Accepted: [kind] was right. Ignored: it was not. */
        val accepted: Boolean,
        val at: Long,
        /** Given back to the Dell, which read it ([dellBound]); a phone model's label never leaves. */
        val sent: Boolean = false,
    )

    @Serializable
    private data class Book(val pending: List<Pending> = emptyList(), val labels: List<Label> = emptyList())

    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private suspend fun read(): Book =
        withContext(Dispatchers.IO) { runCatching { if (file.exists()) json.decodeFromString(Book.serializer(), file.readText()) else Book() }.getOrDefault(Book()) }

    private suspend fun write(b: Book) =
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

    /** A model's reading became proposal [p.changeId]; its label is his answer to that card. */
    suspend fun proposed(p: Pending) = lock.withLock { read().let { b -> write(b.copy(pending = b.pending.filterNot { it.changeId == p.changeId } + p)) } }

    /** He answered proposal [changeId]: the reading behind it, if a model's, becomes a label. */
    suspend fun decided(changeId: Long, accepted: Boolean, nowMs: Long) {
        lock.withLock {
            val b = read()
            if (b.pending.none { it.changeId == changeId }) return@withLock
            val (pending, labels) = settle(b.pending, b.labels, changeId, accepted, nowMs)
            write(Book(pending, labels))
        }
    }

    suspend fun labels(): List<Label> = lock.withLock { read().labels }

    /** His answers to the Dell's own readings, not yet given back to it (2026-10-09: "training the p4 model"). */
    suspend fun dellBound(): List<Label> = lock.withLock { read().labels.filter { !it.sent && it.readBy.startsWith("dell") } }

    suspend fun markSent(ids: Set<String>) =
        lock.withLock { read().let { b -> write(b.copy(labels = b.labels.map { if (it.messageId in ids) it.copy(sent = true) else it })) } }

    companion object {
        const val PENDING_MS = 7L * 24 * 60 * 60_000L
        const val MAX_LABELS = 2_000

        /** Pure: the pending list and labels after an answer to [changeId] at [nowMs]. */
        fun settle(pending: List<Pending>, labels: List<Label>, changeId: Long, accepted: Boolean, nowMs: Long): Pair<List<Pending>, List<Label>> {
            val p = pending.firstOrNull { it.changeId == changeId }
            val kept = pending.filter { it.changeId != changeId && nowMs - it.at < PENDING_MS }
            if (p == null) return kept to labels
            val label = Label(p.messageId, p.text, p.chat, p.group, p.kind, p.readBy, accepted, nowMs)
            return kept to (labels.filterNot { it.messageId == p.messageId } + label).takeLast(MAX_LABELS)
        }
    }
}
