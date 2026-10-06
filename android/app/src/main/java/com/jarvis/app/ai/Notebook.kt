package com.jarvis.app.ai

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One thing he told Jarvis to keep ("remember I don't gym on Fridays"), in his words. */
@Serializable
data class Note(val id: String, val text: String, val at: Long)

/** One exchange with the on-phone brain: what he asked, what it said, how long it took. */
@Serializable
data class Exchange(val at: Long, val asked: String, val said: String, val via: String, val ms: Long)

/**
 * What the on-phone brain keeps between conversations (2026-10-07): the facts he asks it to
 * remember, and the last exchanges so a follow-up ("and tomorrow?") has something to follow.
 * A file, like [com.jarvis.app.data.local.MessageMemory]: no Room migration for a list that
 * only this package reads, and a corrupt file costs the notes, never the app.
 */
class Notebook(private val dir: File) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val notesFile get() = File(dir, "notes.json")
    private val talkFile get() = File(dir, "talk.json")

    suspend fun notes(): List<Note> = lock.withLock { read(notesFile, Note.serializer()) }

    /** Keep [text]; the same words again are not kept twice. */
    suspend fun remember(text: String, now: Long = System.currentTimeMillis()): Note =
        lock.withLock {
            val list = read(notesFile, Note.serializer()).toMutableList()
            val clean = text.trim().removeSuffix(".")
            list.firstOrNull { it.text.equals(clean, ignoreCase = true) }?.let { return@withLock it }
            val note = Note(java.util.UUID.randomUUID().toString(), clean, now)
            list += note
            write(notesFile, Note.serializer(), list.takeLast(MAX_NOTES))
            note
        }

    /** Forget the notes that contain [needle]; how many went. */
    suspend fun forget(needle: String): Int =
        lock.withLock {
            val list = read(notesFile, Note.serializer())
            val kept = list.filterNot { it.text.contains(needle.trim(), ignoreCase = true) }
            write(notesFile, Note.serializer(), kept)
            list.size - kept.size
        }

    suspend fun recent(limit: Int = 4, withinMs: Long = 20 * 60_000L, now: Long = System.currentTimeMillis()): List<Exchange> =
        lock.withLock { read(talkFile, Exchange.serializer()).filter { now - it.at <= withinMs }.takeLast(limit) }

    suspend fun log(e: Exchange) =
        lock.withLock { write(talkFile, Exchange.serializer(), (read(talkFile, Exchange.serializer()) + e).takeLast(MAX_TALK)) }

    private suspend fun <T> read(f: File, s: kotlinx.serialization.KSerializer<T>): List<T> =
        withContext(Dispatchers.IO) {
            if (!f.exists()) return@withContext emptyList()
            runCatching { json.decodeFromString(ListSerializer(s), f.readText()) }.getOrDefault(emptyList())
        }

    private suspend fun <T> write(f: File, s: kotlinx.serialization.KSerializer<T>, list: List<T>) =
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(json.encodeToString(ListSerializer(s), list))
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }

    companion object {
        const val MAX_NOTES = 200
        const val MAX_TALK = 200
    }
}
