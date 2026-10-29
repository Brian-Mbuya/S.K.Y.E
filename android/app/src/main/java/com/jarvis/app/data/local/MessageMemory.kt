package com.jarvis.app.data.local

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One message Jarvis read, and what he made of it. */
@Serializable
data class HeardMessage(
    val id: String,
    /** The conversation, lowercased — "eb1/cs/23". */
    val convo: String,
    val convoTitle: String,
    val sender: String? = null,
    val text: String,
    val at: Long,
    val group: Boolean,
    /** A [com.jarvis.app.brain.MessageReader.Kind] name. */
    val kind: String,
    /** The line on the screen: "Silvia: COSC 464 at 16:00 is on". */
    val summary: String,
    /** What it points at: a class occurrence, an event, a proposal. */
    val ref: String? = null,
    /** "rules", or "model" once the Dell's model read it. */
    val via: String = "rules",
    /**
     * A model's reading landed (the Dell's or the phone's): no brain reads it again. Until 2026-10-09
     * it meant "sent to the Dell", set before the call — so a line the Dell never answered (off,
     * over budget, an error) was read by neither brain.
     */
    val modelAsked: Boolean = false,
    /** The Dell's side: asked / read / skipped / failed, and when it was asked ([com.jarvis.app.ai.ReadState]). */
    val dellOutcome: String? = null,
    val dellAt: Long? = null,
    /** The phone model's side: read / failed, and how many times it tried (at most two). */
    val phoneOutcome: String? = null,
    val phoneTries: Int = 0,
    /** Which model read it, as data (dual brain M4): "dell" or "phone"; null while only the rules have. */
    val readBy: String? = null,
    /** The app it came from ("com.whatsapp"), so a tap opens that chat (redesign v2); null on older rows. */
    val pkg: String? = null,
)

/**
 * The phone's memory of the conversations it read (2026-09-23): the last few
 * days of messages from the chats it listens to, each with Jarvis's reading.
 * It is what lets "4pm class iko" be read against the listing Silvia posted
 * the day before, and "It's today guys" against the Rotaract poster, and it is
 * what the MESSAGES section shows.
 *
 * A small file, not a Room table, on purpose: a table means a schema change,
 * and this app's Room still rebuilds itself on one — which would wipe the gym
 * history, the trips and the ledger to add a list of chat lines. Four days,
 * four hundred lines, one JSON file behind a lock.
 */
class MessageMemory(private val file: File) {
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val serializer = ListSerializer(HeardMessage.serializer())
    private var cache: MutableList<HeardMessage>? = null

    private suspend fun load(): MutableList<HeardMessage> {
        cache?.let { return it }
        val read =
            withContext(Dispatchers.IO) {
                runCatching { if (file.exists()) json.decodeFromString(serializer, file.readText()) else emptyList() }.getOrDefault(emptyList())
            }
        return read.toMutableList().also { cache = it }
    }

    private suspend fun save(list: List<HeardMessage>) {
        withContext(Dispatchers.IO) {
            runCatching {
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(json.encodeToString(serializer, list))
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
            }
        }
    }

    /** Keep a message; false when it was already kept (WhatsApp re-posts a chat as it grows). */
    suspend fun add(message: HeardMessage, now: Long = System.currentTimeMillis()): Boolean =
        lock.withLock {
            val list = load()
            if (list.any { it.id == message.id }) return@withLock false
            list += message
            val kept = list.filter { now - it.at <= KEEP_MS }.sortedBy { it.at }.takeLast(MAX)
            list.clear()
            list += kept
            save(list)
            true
        }

    suspend fun update(id: String, change: (HeardMessage) -> HeardMessage) =
        lock.withLock {
            val list = load()
            val i = list.indexOfFirst { it.id == id }
            if (i >= 0) {
                list[i] = change(list[i])
                save(list)
            }
        }

    /** Take one line out, so a line that failed can be read again under its own id. */
    suspend fun remove(id: String) =
        lock.withLock {
            val list = load()
            if (list.removeAll { it.id == id }) save(list)
        }

    suspend fun byId(id: String): HeardMessage? = lock.withLock { load().firstOrNull { it.id == id } }

    suspend fun since(atMs: Long): List<HeardMessage> = lock.withLock { load().filter { it.at >= atMs }.sortedBy { it.at } }

    suspend fun conversation(convo: String, sinceMs: Long): List<HeardMessage> =
        lock.withLock { load().filter { it.convo == convo && it.at >= sinceMs }.sortedBy { it.at } }

    companion object {
        const val KEEP_MS = 4L * 24 * 60 * 60_000L
        const val MAX = 400

        /**
         * One id per line: the same message re-posted is the same line. [stamp] is
         * the message's own time when the app gives one (MessagingStyle), so the
         * same "iko" said on two days is two lines.
         */
        fun idOf(convo: String, sender: String?, text: String, stamp: Long? = null): String =
            "m" + (convo + "|" + (sender ?: "") + "|" + text.trim() + "|" + (stamp?.div(60_000L) ?: "")).hashCode().toUInt().toString(16)
    }
}
