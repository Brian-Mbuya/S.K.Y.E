package com.jarvis.app.notifications

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Where a reminder came from: the chat, who said it, when, and their words. */
@Serializable
data class Source(val chat: String, val sender: String? = null, val at: Long, val excerpt: String)

@Serializable
data class Provenance(val title: String, val fireAt: Long, val sources: List<Source>)

/**
 * Where each reminder read off a message came from (2026-10-07, repair notes P). A file, not a
 * Room column: the Dell's window replaces the phone's own reminder rows with its copies (no
 * source on them), so the source is kept beside the reminder, found again by its words and
 * minute. One event posted in three groups is one reminder with three sources.
 */
class ProvenanceBook(private val file: File, private val keepMs: Long = KEEP_MS) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(Provenance.serializer())

    suspend fun add(title: String, fireAt: Long, source: Source, nowMs: Long = System.currentTimeMillis()) =
        lock.withLock {
            val all = read().toMutableList()
            val i = all.indexOfFirst { match(it, title, fireAt) }
            if (i >= 0) {
                val p = all[i]
                if (p.sources.none { it.chat.equals(source.chat, true) && it.excerpt == source.excerpt }) all[i] = p.copy(sources = (p.sources + source).takeLast(MAX_SOURCES))
            } else {
                all += Provenance(title, fireAt, listOf(source))
            }
            write(all.filter { it.fireAt > nowMs - keepMs }.takeLast(MAX))
        }

    /** The sources of the reminder with these words, ringing within a few minutes of [fireAt]. */
    suspend fun of(title: String, fireAt: Long): Provenance? = lock.withLock { read().firstOrNull { match(it, title, fireAt) } }

    /** The newest source kept under these words, at any time: a task has no time of its own (2026-10-27). */
    suspend fun latest(title: String): Provenance? = lock.withLock { read().lastOrNull { LocalReminders.displayTitle(it.title).equals(LocalReminders.displayTitle(title), ignoreCase = true) } }

    /** "From Isaac Kahura in GDG Core Team 26/27: “…”" (+ "· also in 2 other groups"). */
    fun line(p: Provenance): String {
        val first = p.sources.first()
        val who = first.sender?.let { "$it in ${first.chat}" } ?: first.chat
        val more = p.sources.drop(1).map { it.chat }.distinct().filter { !it.equals(first.chat, true) }
        return "From $who: “${first.excerpt.take(140)}”" + if (more.isEmpty()) "" else " · also in ${more.joinToString(", ")}"
    }

    private fun match(p: Provenance, title: String, fireAt: Long) =
        kotlin.math.abs(p.fireAt - fireAt) <= MATCH_MS && LocalReminders.displayTitle(p.title).equals(LocalReminders.displayTitle(title), ignoreCase = true)

    private suspend fun read(): List<Provenance> =
        withContext(Dispatchers.IO) { if (!file.exists()) emptyList() else runCatching { json.decodeFromString(ser, file.readText()) }.getOrDefault(emptyList()) }

    private suspend fun write(list: List<Provenance>) =
        withContext(Dispatchers.IO) {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(ser, list))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }

    companion object {
        const val MATCH_MS = 5 * 60_000L
        const val KEEP_MS = 3L * 24 * 60 * 60_000L
        const val MAX = 300
        const val MAX_SOURCES = 6
    }
}

/**
 * The message a task is being made from, carried with the work (2026-10-27): whatever queues a task while this is in the
 * coroutine's context records it as the task's source, so a tap on the task says the chat, who, when and the words.
 */
class TaskOrigin(val source: Source) : kotlin.coroutines.AbstractCoroutineContextElement(TaskOrigin) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<TaskOrigin>
}
