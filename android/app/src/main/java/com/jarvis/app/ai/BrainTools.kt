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

    /**
     * What mattered in his chats since [sinceMs], by what Jarvis made of each line: changes,
     * events, tasks, reminders and questions to him first; chatter left out. One line each.
     */
    fun importantMessages(all: List<HeardMessage>, sinceMs: Long, zone: ZoneId = ZoneId.systemDefault(), limit: Int = 10): List<String> {
        val order = listOf("CHANGE", "EVENT", "TASK", "REMINDER", "ASK", "CONFIRM", "LISTING")
        return all.filter { it.at >= sinceMs && it.kind in order }
            .sortedWith(compareBy<HeardMessage> { order.indexOf(it.kind) }.thenByDescending { it.at })
            .take(limit)
            .sortedBy { it.at }
            .map { m ->
                val who = m.sender?.let { s -> if (m.group) "$s in ${m.convoTitle}" else s } ?: m.convoTitle
                "${Instant.ofEpochMilli(m.at).atZone(zone).format(DAY_HM)} [${m.kind.lowercase()}] $who: ${m.summary.ifBlank { m.text }.replace('\n', ' ').take(160)}"
            }
    }

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(15, TimeUnit.SECONDS).build()
    }

    // His own details never go into a web query, whatever the model wrote.
    private val PRIVATE = Regex("""(?:\+?254|\b0)7\d{8}\b|\b[\w.+-]+@[\w-]+\.[\w.]+\b|-?\d{1,3}\.\d{4,}""")

    /** An answer is about the question when it names one of its words: "about kenya" came back as KeePass (2026-10-12). */
    fun about(answer: String, query: String): Boolean {
        val words = query.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length > 3 }
        return words.isEmpty() || words.any { answer.lowercase().contains(it) }
    }

    suspend fun web(raw: String): ToolResult =
        withContext(Dispatchers.IO) {
            val q = raw.replace(PRIVATE, "").trim()
            if (q.length < 2) return@withContext ToolResult(ToolResult.Status.REFUSED, "Nothing to look up.")
            val enc = URLEncoder.encode(q, "UTF-8")
            val ddg = runCatching { get("https://api.duckduckgo.com/?q=$enc&format=json&no_html=1&skip_disambig=1") }
            if (ddg.isFailure) return@withContext ToolResult(ToolResult.Status.FAILED, "No internet right now, so I can't look that up.")
            val answer = ddg.getOrNull()?.let { body ->
                val o = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
                listOf("Answer", "AbstractText", "Definition").firstNotNullOfOrNull { k -> (o?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }
            }?.takeIf { about(it, q) }
            val wiki = answer ?: runCatching {
                val search = Json.parseToJsonElement(get("https://en.wikipedia.org/w/api.php?action=opensearch&limit=1&namespace=0&format=json&search=$enc")) as JsonArray
                val title = ((search.getOrNull(1) as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull ?: return@runCatching null
                val page = Json.parseToJsonElement(get("https://en.wikipedia.org/api/rest_v1/page/summary/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8"))) as JsonObject
                (page["extract"] as? JsonPrimitive)?.contentOrNull
            }.getOrNull()
            if (wiki.isNullOrBlank()) ToolResult(ToolResult.Status.NO_OP, "The web had no clear answer for “$q”.")
            else ToolResult(ToolResult.Status.DONE, wiki.take(700))
        }

    /**
     * Today's weather from Open-Meteo (free, no key), for the town: the point is rounded to a
     * tenth of a degree (~10 km), so his own spot never leaves the phone. Null when offline.
     */
    suspend fun weather(lat: Double, lon: Double): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val la = "%.1f".format(java.util.Locale.ROOT, lat)
                val lo = "%.1f".format(java.util.Locale.ROOT, lon)
                val o =
                    Json.parseToJsonElement(
                        get("https://api.open-meteo.com/v1/forecast?latitude=$la&longitude=$lo&current=temperature_2m,precipitation,weather_code&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=2&timezone=auto"),
                    ) as JsonObject
                val cur = o["current"] as? JsonObject
                val daily = o["daily"] as? JsonObject
                fun d(k: String, i: Int) = ((daily?.get(k) as? JsonArray)?.getOrNull(i) as? JsonPrimitive)?.contentOrNull
                val now = cur?.let { "now ${(it["temperature_2m"] as? JsonPrimitive)?.contentOrNull}°C, ${WMO[(it["weather_code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()] ?: "—"}" }
                listOfNotNull(
                    now,
                    "today ${d("temperature_2m_min", 0)}–${d("temperature_2m_max", 0)}°C, rain chance ${d("precipitation_probability_max", 0)}%",
                    "tomorrow ${d("temperature_2m_min", 1)}–${d("temperature_2m_max", 1)}°C, rain chance ${d("precipitation_probability_max", 1)}%",
                ).joinToString("; ")
            }.getOrNull()
        }

    private val WMO =
        mapOf(0 to "clear", 1 to "mostly clear", 2 to "partly cloudy", 3 to "overcast", 45 to "fog", 48 to "fog", 51 to "light drizzle", 53 to "drizzle", 55 to "heavy drizzle",
            61 to "light rain", 63 to "rain", 65 to "heavy rain", 80 to "showers", 81 to "showers", 82 to "heavy showers", 95 to "thunderstorm", 96 to "thunderstorm", 99 to "thunderstorm")

    /** A GET with the short timeouts above; throws when offline or not 2xx. */
    fun getText(url: String): String = get(url)

    private fun get(url: String): String =
        http.newCall(Request.Builder().url(url).header("User-Agent", "Jarvis-phone/1.0").build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            r.body?.string().orEmpty()
        }
}
