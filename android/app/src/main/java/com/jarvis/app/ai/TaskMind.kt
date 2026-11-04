package com.jarvis.app.ai

import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.brain.MessageIntake
import com.jarvis.app.data.remote.TaskEarlier
import com.jarvis.app.data.remote.TaskReadIn
import com.jarvis.app.data.remote.TaskReadOut
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A message becomes a task only on the P4's word, in the P4's words (2026-11-04). Of the 12 tasks messages made in the week
 * to 3 Nov he marked 5 as not tasks and cleared 5 more, and a name was the line cut down. So a line the rules or the phone's
 * model take for a task waits here, in a file so a restart keeps it, while the Dell reads it with its chat
 * (`POST /learning/task-read`) and either names it or turns it down.
 *
 * The Dell is unreliable, so a line is asked about again on each tick; after a day with no answer the old way stands and the
 * task is made under the rules' name, because a real job lost is worse than a clumsy name.
 */
object TaskMind {
    private const val TAG = "jarvis.taskmind"
    const val WAIT_MS = 24 * 60 * 60_000L
    private const val HISTORY_MS = 6 * 60 * 60_000L
    private const val HISTORY_LINES = 4

    @Serializable
    data class Held(
        val messageId: String,
        val convo: String,
        val text: String,
        val chat: String,
        val group: Boolean,
        val sender: String? = null,
        val at: Long,
        /** The name the rules or the phone's model gave it: used only if the Dell never answers. */
        val fallback: String,
        val detail: String,
        val what: String,
        val heldAt: Long,
    )

    sealed interface Outcome {
        data class Make(val title: String) : Outcome

        data object Decline : Outcome

        data object Wait : Outcome
    }

    /** What the Dell's answer (null: it could not be asked) means for a line held since [Held.heldAt]. */
    fun outcome(held: Held, read: TaskReadOut?, nowMs: Long): Outcome =
        when {
            read?.task == true && !read.title.isNullOrBlank() -> Outcome.Make(read.title)
            read?.task == false -> Outcome.Decline
            nowMs - held.heldAt >= WAIT_MS -> Outcome.Make(held.fallback)
            else -> Outcome.Wait
        }

    private val lock = Mutex()
    private val running = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(Held.serializer())

    private fun file(app: JarvisApp) = File(app.filesDir, "tasks_held.json")

    private fun read(app: JarvisApp): List<Held> =
        runCatching { json.decodeFromString(list, file(app).readText()) }.getOrDefault(emptyList())

    private fun write(app: JarvisApp, held: List<Held>) {
        runCatching {
            val f = file(app)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(json.encodeToString(list, held))
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }

    /** Kept until the Dell has spoken; the same line heard twice waits once. */
    suspend fun hold(app: JarvisApp, held: Held) =
        lock.withLock {
            val now = read(app)
            if (now.none { it.messageId == held.messageId }) write(app, now + held)
        }

    /** One pass over what waits, a line at a time: the P4 serves one job. Another pass already running is left to finish. */
    suspend fun drain(app: JarvisApp, nowMs: Long = System.currentTimeMillis()): Int {
        if (!running.tryLock()) return 0
        try {
            var settled = 0
            for (h in lock.withLock { read(app) }) {
                val out = outcome(h, ask(app, h), nowMs)
                if (out == Outcome.Wait) continue
                if (out is Outcome.Make) MessageIntake.addFromP4(app, out.title, h)
                else EventLog.record(app.container.database, EventType.TASK_DECLINED, null, mapOf("title" to h.fallback, "in" to h.chat))
                lock.withLock { write(app, read(app).filterNot { it.messageId == h.messageId }) }
                settled++
            }
            return settled
        } finally {
            running.unlock()
        }
    }

    private suspend fun ask(app: JarvisApp, h: Held): TaskReadOut? =
        runCatching {
            val c = app.container
            val token = c.settings.token.first()
            if (token.isBlank()) return null
            val earlier =
                c.messages.conversation(h.convo, h.at - HISTORY_MS).filter { it.at < h.at }.takeLast(HISTORY_LINES)
                    .map { TaskEarlier(it.sender, it.text.take(600)) }
            c.api(c.settings.baseUrl.first()).taskRead(
                "Bearer $token",
                TaskReadIn(h.text.take(1200), h.chat.take(120), h.group, h.sender?.take(80), earlier),
            )
        }.onFailure { Log.i(TAG, "the Dell did not answer: ${it.javaClass.simpleName}") }.getOrNull()
}
