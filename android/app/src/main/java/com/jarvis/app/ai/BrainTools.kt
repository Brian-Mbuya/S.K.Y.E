package com.jarvis.app.ai

import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.EventLog
import com.jarvis.app.brain.EventType
import com.jarvis.app.data.local.CachedTask
import com.jarvis.app.data.local.HeardMessage
import com.jarvis.app.reasoning.ToolCall
import com.jarvis.app.reasoning.ToolResult
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * The hands behind the on-phone brain's own tools (2026-10-07). Each one works with the
 * Dell off: tasks land in the phone's list at once and reach the Dell through the outbox,
 * notes live in [Notebook], messages come from [com.jarvis.app.data.local.MessageMemory],
 * and the web is used only when the phone has internet, and said so when it has not.
 */
object BrainTools {
    private val DAY_HM = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)

    suspend fun perform(app: JarvisApp, call: ToolCall): ToolResult {
        val c = app.container
        val arg = { k: String -> call.args[k].orEmpty().trim() }
        return when (call.tool) {
            "add_task" -> {
                val title = arg("title")
                // On the phone's list now (the Dell's copy replaces it on the next sync).
                c.database.taskDao().put(listOf(CachedTask("local:" + java.util.UUID.randomUUID(), title, "added by Jarvis", "pending", System.currentTimeMillis())))
                c.outbox.queueTask(title)
                EventLog.record(c.database, EventType.TASK_CREATED, "brain", mapOf("chars" to title.length))
                ToolResult(ToolResult.Status.DONE, "Task added: $title.")
            }
            "complete_task" -> {
                val open = c.database.taskDao().pending()
                val hit = bestMatch(arg("title"), open) ?: return ToolResult(ToolResult.Status.NO_OP, "No open task matches “${arg("title")}”.")
                c.database.taskDao().setStatus(hit.id, "done")
                if (!hit.id.startsWith("local:")) c.outbox.queueTaskComplete(hit.id)
                EventLog.record(c.database, EventType.TASK_COMPLETED, hit.id, mapOf("via" to "brain"), outcome = "completed")
                ToolResult(ToolResult.Status.DONE, "Ticked off: ${hit.title}.")
            }
            "remember" -> {
                val n = c.notebook.remember(arg("fact"))
                ToolResult(ToolResult.Status.DONE, "Noted: ${n.text}.", undo = ToolCall("forget", mapOf("what" to n.text)))
            }
            "forget" -> {
                val gone = c.notebook.forget(arg("what"))
                if (gone == 0) ToolResult(ToolResult.Status.NO_OP, "Nothing like that in my notes.") else ToolResult(ToolResult.Status.DONE, "Forgotten ($gone).")
            }
            "search_messages" -> {
                val since = System.currentTimeMillis() - 4L * 24 * 60 * 60_000L
                val hits = searchMessages(c.messages.since(since), arg("query"))
                if (hits.isEmpty()) ToolResult(ToolResult.Status.NO_OP, "No message in the last 4 days matches “${arg("query")}”.")
                else ToolResult(ToolResult.Status.DONE, hits.joinToString("\n"))
            }
            "web_lookup" -> web(arg("query"))
            else -> ToolResult(ToolResult.Status.REFUSED, "Not a brain tool.")
        }
    }

    /** The open task whose title shares the most words with [needle]; null when none shares any. */
    fun bestMatch(needle: String, open: List<CachedTask>): CachedTask? {
        val words = needle.lowercase().split(Regex("""\W+""")).filter { it.length > 2 }.toSet()
        if (words.isEmpty()) return null
        return open.map { t -> t to t.title.lowercase().split(Regex("""\W+""")).count { it in words } }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }?.first
    }

    /** Up to 8 lines, newest last: "Tue 18:10 Davis in GDG Chuka: …". */
    fun searchMessages(all: List<HeardMessage>, query: String, zone: ZoneId = ZoneId.systemDefault()): List<String> {
        val words = query.lowercase().split(Regex("""\W+""")).filter { it.length > 2 }
        if (words.isEmpty()) return emptyList()
        return all
            .map { m -> m to words.count { w -> listOf(m.convoTitle, m.sender.orEmpty(), m.text, m.summary).any { it.lowercase().contains(w) } } }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<HeardMessage, Int>> { it.second }.thenByDescending { it.first.at })
            .take(8)
            .map { it.first }
            .sortedBy { it.at }
            .map { m ->
                val who = m.sender?.let { s -> if (m.group) "$s in ${m.convoTitle}" else s } ?: m.convoTitle
                "${Instant.ofEpochMilli(m.at).atZone(zone).format(DAY_HM)} $who: ${m.text.replace('\n', ' ').take(180)}"
            }
    }

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
    }

    // His own details never go into a web query, whatever the model wrote.
    private val PRIVATE = Regex("""(?:\+?254|\b0)7\d{8}\b|\b[\w.+-]+@[\w-]+\.[\w.]+\b|-?\d{1,3}\.\d{4,}""")

    private suspend fun web(raw: String): ToolResult =
        withContext(Dispatchers.IO) {
            val q = raw.replace(PRIVATE, "").trim()
            if (q.length < 2) return@withContext ToolResult(ToolResult.Status.REFUSED, "Nothing to look up.")
            val enc = URLEncoder.encode(q, "UTF-8")
            val ddg = runCatching { get("https://api.duckduckgo.com/?q=$enc&format=json&no_html=1&skip_disambig=1") }
            if (ddg.isFailure) return@withContext ToolResult(ToolResult.Status.FAILED, "No internet right now, so I can't look that up.")
            val answer = ddg.getOrNull()?.let { body ->
                val o = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
                listOf("Answer", "AbstractText", "Definition").firstNotNullOfOrNull { k -> (o?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }
            }
            val wiki = answer ?: runCatching {
                val search = Json.parseToJsonElement(get("https://en.wikipedia.org/w/api.php?action=opensearch&limit=1&namespace=0&format=json&search=$enc")) as JsonArray
                val title = ((search.getOrNull(1) as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull ?: return@runCatching null
                val page = Json.parseToJsonElement(get("https://en.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8"))) as JsonObject
                (page["extract"] as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
            if (wiki.isNullOrBlank()) ToolResult(ToolResult.Status.NO_OP, "The web had no clear answer for “$q”.")
            else ToolResult(ToolResult.Status.DONE, wiki.take(700))
        }

    private fun get(url: String): String =
        http.newCall(Request.Builder().url(url).header("User-Agent", "Jarvis-phone/1.0").build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            r.body?.string().orEmpty()
        }
}
