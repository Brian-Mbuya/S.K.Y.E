package com.jarvis.app.ai

import android.content.Context
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What is going on (2026-10-12, Brian: "can it also know current affairs … like the ongoing lecturers strike").
 * Kenya's headlines and a topic's, from Google News' public feed (a personal feed reader: titles and sources only,
 * never the articles), kept for a while so a question offline still has an answer, said with how old it is.
 *
 * Read in code: a headline is what a paper printed, never a model's paraphrase. And what touches him is said as
 * such: a lecturers' strike means his classes may not run.
 */
object NewsBook {
    data class Item(val title: String, val source: String, val at: Long)

    private const val PREFS = "jarvis_news"
    private const val FRESH_MS = 2 * 60 * 60_000L

    /** "news", "what's happening", "current affairs", "the strike", "habari za leo", "mgomo". */
    val ASKS = Regex("""(?i)\b(news|headlines?|current affairs|what'?s happening|what is happening|what'?s going on|habari za (?:leo|kenya|nchi)|strike|mgomo|uasu)\b""")

    /** A strike by the people who teach him: "Lecturers' strike", "UASU", "dons down tools". */
    private val STRIKE = Regex("""(?i)\b(lecturers?['’]?|uasu|dons|university staff|kusu|university workers)\b.*\b(strike|down tools?|walk ?out|industrial action|go-?slow)\b|\b(strike|down tools?)\b.*\b(lecturers?|uasu|dons|universities)\b""")
    private val ENDED = Regex("""(?i)\b(call(?:s|ed)? off|end(?:s|ed)?|suspend(?:s|ed)?|resum(?:e|es|ed|ption)|back to class|return to work|deal (?:signed|reached))\b""")

    /** The items in a Google News RSS document, newest first. */
    fun parse(xml: String): List<Item> {
        val out = mutableListOf<Item>()
        val fmt = DateTimeFormatter.RFC_1123_DATE_TIME
        for (m in Regex("""<item>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
            val body = m.groupValues[1]
            val raw = Regex("""<title>(.*?)</title>""", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)?.let(::unescape) ?: continue
            val source = Regex("""<source[^>]*>(.*?)</source>""", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)?.let(::unescape).orEmpty()
            // The feed ends each title with " - Source": said once, as the source.
            val title = if (source.isNotBlank() && raw.endsWith(" - $source")) raw.removeSuffix(" - $source") else raw
            val at = Regex("""<pubDate>(.*?)</pubDate>""").find(body)?.groupValues?.get(1)?.let { runCatching { ZonedDateTime.parse(it.trim(), fmt).toInstant().toEpochMilli() }.getOrNull() } ?: 0L
            out += Item(title.trim(), source.trim(), at)
        }
        return out.distinctBy { it.title.lowercase(Locale.ROOT) }.sortedByDescending { it.at }
    }

    // Styled letters ("𝗞𝗮𝗶𝗺𝗼𝘀𝗶", seen in the strike's feed 10-12) read as plain ones.
    private fun unescape(s: String) =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).replace("<![CDATA[", "").replace("]]>", "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&apos;", "'")

    /** The feed for [topic] (null: Kenya's top stories), from the last week. */
    fun url(topic: String?): String =
        if (topic.isNullOrBlank()) "https://news.google.com/rss?hl=en-KE&gl=KE&ceid=KE:en"
        else "https://news.google.com/rss/search?q=" + URLEncoder.encode("$topic when:7d", "UTF-8") + "&hl=en-KE&gl=KE&ceid=KE:en"

    /** The topic a question asks about: the strike is the lecturers' one; "news about X" is X; plain "news" is none. */
    fun topic(question: String): String? {
        val low = question.lowercase(Locale.ROOT)
        if (Regex("""\b(strike|mgomo|uasu)\b""").containsMatchIn(low)) return "lecturers strike Kenya"
        val about = Regex("""\b(?:news|headlines?|happening|going on)\s+(?:about|on|in|with|regarding|at)\s+(.{2,60}?)[?.!]*$""").find(low)?.groupValues?.get(1)?.trim()
        return about?.takeUnless { it in setOf("kenya", "today", "the country") }
    }

    /** Fresh items for [topic], from the cache when it is under two hours old, else the web; the cache when offline. */
    suspend fun items(context: Context, topic: String?, nowMs: Long = System.currentTimeMillis()): Pair<List<Item>, Long>? =
        withContext(Dispatchers.IO) {
            val key = topic ?: "top"
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val cachedAt = prefs.getLong("$key.at", 0L)
            val cached = prefs.getString(key, null)
            if (cached != null && nowMs - cachedAt < FRESH_MS) return@withContext parse(cached) to cachedAt
            val fetched = runCatching { BrainTools.getText(url(topic)) }.getOrNull()
            if (fetched != null && fetched.contains("<item>")) {
                prefs.edit().putString(key, fetched).putLong("$key.at", nowMs).apply()
                return@withContext parse(fetched) to nowMs
            }
            cached?.let { parse(it) to cachedAt }
        }

    /**
     * The latest strike headline, kept fresh by the worker ([refreshStrike]) for the class heads-up to say: a class
     * during a lecturers' strike may not run. Null when no strike is in the news.
     */
    @Volatile var strike: Item? = null

    /** From the worker, each tick: the strike's feed (cached two hours), and what it says now. */
    suspend fun refreshStrike(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val got = items(context, "lecturers strike Kenya", nowMs) ?: return
        strike = strikeOn(got.first, nowMs)
    }

    /** Whether the lecturers are out, by the latest word on it in [items] from the last [days] days. */
    fun strikeOn(items: List<Item>, nowMs: Long, days: Long = 10): Item? {
        val recent = items.filter { nowMs - it.at <= days * 24 * 60 * 60_000L && STRIKE.containsMatchIn(it.title) }
        val latest = recent.maxByOrNull { it.at } ?: return null
        return latest.takeUnless { ENDED.containsMatchIn(it.title) }
    }

    /** The answer: up to five headlines with their papers and days, and what a strike means for him. */
    fun answer(items: List<Item>, fetchedAt: Long, topic: String?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        if (items.isEmpty()) return if (topic == null) "No headlines — the phone couldn't reach the news." else "Nothing in the news on that this week."
        val day = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
        // On a topic, what is about it leads (2026-10-12, the robot: "teacher recognition programme" led the strike).
        val words = topic?.lowercase(Locale.ROOT)?.split(Regex("""\s+"""))?.filter { it.length > 3 && it != "kenya" }.orEmpty()
        fun relevance(i: Item) = words.count { i.title.lowercase(Locale.ROOT).contains(it.trimEnd('s')) } + (if (topic?.contains("strike") == true && STRIKE.containsMatchIn(i.title)) 3 else 0)
        val ranked = if (words.isEmpty()) items else items.filter { relevance(it) > 0 }.ifEmpty { items }.sortedWith(compareByDescending<Item> { relevance(it) }.thenByDescending { it.at })
        val lines = ranked.take(5).map { i -> "• ${i.title}" + listOfNotNull(i.source.takeIf { it.isNotBlank() }, i.at.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).format(day) }).joinToString(", ", " (", ")") }
        val strike = strikeOn(items, nowMs)
        val means = strike?.let { "\nFor you: the lecturers' strike is still in the news — a class may not run. Check your class group before you go in." }.orEmpty()
        val age = ((nowMs - fetchedAt) / 60_000L).let { if (it >= 60) "\n(as of ${it / 60} h ago)" else "" }
        return lines.joinToString("\n") + means + age
    }
}
