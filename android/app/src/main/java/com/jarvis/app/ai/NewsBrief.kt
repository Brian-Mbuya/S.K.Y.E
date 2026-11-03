package com.jarvis.app.ai

import android.content.Context
import com.jarvis.app.brain.BodySense
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The morning's news, picked for him (2026-10-13, Brian: "scan news each morning, and informs me on ongoing relevant
 * stuff about the world that i need to know, relevant news, from the data you get in the whatsapp messages").
 *
 * What his chats talk about decides the topics: the last four days of messages ([com.jarvis.app.data.local.MessageMemory])
 * are counted against [TOPICS], each a set of words people use for it (English and Swahili), and the topics said in
 * at least [MIN_MENTIONS] messages are looked up. Then Kenya's top stories, the ones that touch daily life first.
 * Measured on his real messages (10-13): Google and AI (via his GDG groups), internships, fees and the strike lead.
 *
 * Fetched once a morning by the worker ([refresh]), kept for the day, said once as a card with a quiet push
 * ([notice]), and what "what's the news" answers that day ([said]). Headlines only, in the papers' own words.
 */
object NewsBrief {
    /** A world topic his chats can raise: what it is called, what the news is searched for, the words that mean it. */
    data class Topic(val name: String, val query: String, val words: Regex)

    private fun words(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    val TOPICS =
        listOf(
            Topic("the lecturers' strike", "lecturers strike Kenya", words("""\b(strike|mgomo|uasu|down tools?|industrial action)\b""")),
            Topic("fees and HELB", "HELB university fees Kenya", words("""\b(helb|fees?|capitation|scholarships?|bursar(?:y|ies)|funding model)\b""")),
            Topic("internships and jobs", "internships Kenya graduates", words("""\b(internships?|attachments?|vacanc(?:y|ies)|graduate trainee|job openings?|jobs?)\b""")),
            Topic("Google and AI", "Google AI OpenAI", words("""\b(google|openai|chatgpt|gemini|android|hackathon|artificial intelligence)\b""")),
            Topic("Chuka University", "Chuka University", words("""\bchuka\b""")),
            Topic("fuel and fares", "fuel prices Kenya EPRA", words("""\b(fuel|petrol|diesel|epra|fares?)\b""")),
            Topic("M-Pesa and Safaricom", "Safaricom M-Pesa", words("""\b(m-?pesa|safaricom|fuliza|airtel money)\b""")),
            Topic("protests", "Kenya protests", words("""\b(maandamano|protests?|demonstrations?|teargas)\b""")),
            Topic("power cuts", "Kenya Power outage", words("""\b(blackout|stima|kplc|kenya power|outage)\b""")),
            Topic("floods and heavy rain", "Kenya floods heavy rain", words("""\b(floods?|flooding|heavy rains?|mafuriko)\b""")),
            Topic("taxes", "Kenya Finance Bill tax KRA", words("""\b(finance bill|kra|housing levy|taxes)\b""")),
            Topic("politics", "Kenya parliament Ruto", words("""\b(ruto|raila|gachagua|parliament|cabinet|iebc|serikali)\b""")),
            Topic("health alerts", "Kenya disease outbreak", words("""\b(cholera|mpox|outbreak|nhif)\b""")),
            Topic("football", "Premier League", words("""\b(arsenal|man(?:chester)? (?:united|city)|chelsea|liverpool|premier league|epl|harambee stars|champions league)\b""")),
        )

    /** A topic counts when this many of his messages raise it. */
    const val MIN_MENTIONS = 2

    /** At most this many of his topics, and lines in all. */
    private const val MAX_TOPICS = 3
    private const val MAX_LINES = 5

    /** A headline older than this is not this morning's news. */
    private const val FRESH_MS = 2L * 24 * 60 * 60_000L

    /** In Kenya's top stories, what touches a student's day leads: money, travel, classes, safety. */
    private val TOUCHES = words("""\b(students?|universit(?:y|ies)|lecturers?|strike|fees?|helb|fuel|prices?|fares?|tax|protests?|floods?|rain|power|outage|safaricom|m-?pesa|exams?|kcse|curfew|roads?|police|shilling)\b""")

    /** His topics from [texts] (his messages' words), the most raised first, as (topic, how many messages). */
    fun interests(texts: List<String>): List<Pair<Topic, Int>> =
        TOPICS.map { t -> t to texts.count { t.words.containsMatchIn(it) } }
            .filter { it.second >= MIN_MENTIONS }
            .sortedByDescending { it.second }

    @Serializable
    data class Line(val title: String, val source: String = "", val at: Long = 0L, val topic: String? = null, val mentions: Int = 0)

    @Serializable
    data class Brief(val date: String, val at: Long, val lines: List<Line>, val fact: String? = null)

    /**
     * The brief: for each of his topics (up to three), its freshest headline that is about it; then Kenya's top stories,
     * the ones touching his day first, to five lines. Nothing older than two days.
     */
    fun compose(top: List<NewsBook.Item>, byTopic: List<Triple<Topic, Int, List<NewsBook.Item>>>, nowMs: Long, date: LocalDate): Brief {
        val lines = mutableListOf<Line>()
        val seen = mutableSetOf<String>()
        fun key(t: String) = t.lowercase(Locale.ROOT).take(60)
        for ((topic, mentions, items) in byTopic.take(MAX_TOPICS)) {
            val pick = items.filter { nowMs - it.at in 0..FRESH_MS && topic.words.containsMatchIn(it.title) && key(it.title) !in seen }.maxByOrNull { it.at } ?: continue
            seen += key(pick.title)
            lines += Line(pick.title, pick.source, pick.at, topic.name, mentions)
        }
        val fresh = top.filter { nowMs - it.at in 0..FRESH_MS && key(it.title) !in seen }
        val ranked = fresh.sortedWith(compareByDescending<NewsBook.Item> { TOUCHES.containsMatchIn(it.title) }.thenByDescending { it.at })
        for (i in ranked) {
            if (lines.size >= MAX_LINES) break
            seen += key(i.title)
            lines += Line(i.title, i.source, i.at)
        }
        return Brief(date.toString(), nowMs, lines)
    }

    private const val PREFS = "skye_news_brief"
    private val json = Json { ignoreUnknownKeys = true }

    /** Today's brief, once fetched. */
    fun today(context: Context, date: LocalDate): Brief? =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("brief", null)?.let { json.decodeFromString(Brief.serializer(), it) } }
            .getOrNull()?.takeIf { it.date == date.toString() }

    /**
     * From the worker: once a morning (05:00–12:00), his topics from the last four days of messages, their headlines and
     * Kenya's, kept for the day. Offline, it tries again next tick.
     */
    suspend fun refresh(context: Context, messages: com.jarvis.app.data.local.MessageMemory, now: ZonedDateTime) {
        if (now.hour !in 5..11 || today(context, now.toLocalDate()) != null) return
        val nowMs = now.toInstant().toEpochMilli()
        val texts = runCatching { messages.since(nowMs - 4L * 24 * 60 * 60_000L).map { it.text } }.getOrDefault(emptyList())
        val top = NewsBook.items(context, null, nowMs)?.takeIf { it.second >= nowMs - 3 * 60 * 60_000L }?.first ?: return
        // What he follows (Interests, 2026-10-29): his chats' topics and what he reacts to, a quiet topic left out (kept, not said).
        val found = interests(texts)
        val ranked = Interests.rank(found.associate { it.first.name to it.second }, Interests.read(context), nowMs).filterNot { it.quiet }.map { it.name }
        val ordered = ranked.mapNotNull { n -> TOPICS.firstOrNull { it.name == n }?.let { t -> t to (found.firstOrNull { it.first.name == n }?.second ?: 0) } }
        val byTopic = ordered.take(MAX_TOPICS).map { (t, n) -> Triple(t, n, NewsBook.items(context, t.query, nowMs)?.first.orEmpty()) }
        // One fact a day, his topics first (2026-11-03): only the date leaves the phone.
        val fact = runCatching { BrainTools.getText(DidYouKnow.url(now.toLocalDate())) }.getOrNull()?.let { runCatching { DidYouKnow.pick(it, ordered.map { o -> o.first }.ifEmpty { TOPICS }) }.getOrNull() }
        val brief = compose(top, byTopic, nowMs, now.toLocalDate()).copy(fact = fact)
        if (brief.lines.isEmpty()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("brief", json.encodeToString(Brief.serializer(), brief)).apply()
        Interests.shown(context, brief.lines.mapNotNull { it.topic }.distinct())
    }

    /** The morning card: once he is up, not in class, until the evening; a quiet push the first time it is said. */
    fun notice(brief: Brief, now: ZonedDateTime, awake: Boolean, inClass: Boolean): BodySense.Notice? {
        if (!awake || inClass || now.hour !in 6..17 || brief.lines.isEmpty() || brief.date != now.toLocalDate().toString()) return null
        val first = brief.lines.first()
        val why = brief.lines.mapNotNull { l -> l.topic?.let { "$it (${l.mentions} of your messages)" } }.distinct()
        return BodySense.Notice(
            "news:${brief.date}",
            "This morning: ${first.title}".take(110),
            said(brief, now.zone, heading = false),
            if (why.isEmpty()) "Kenya's top stories" else "picked by what your chats talk about: " + why.joinToString(", "),
            pressing = true,
        )
    }

    private val DAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)

    /** The brief as words: one line a headline, with why it is there. */
    fun said(brief: Brief, zone: ZoneId = ZoneId.systemDefault(), heading: Boolean = true): String {
        val lines =
            brief.lines.map { l ->
                val tail = listOfNotNull(l.source.takeIf { it.isNotBlank() }, l.at.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).format(DAY) }).joinToString(", ")
                "• ${l.title}" + (if (tail.isNotBlank()) " ($tail)" else "") + (l.topic?.let { " — $it, in your chats" } ?: "")
            }
        return (if (heading) "This morning's news for you:\n" else "") + lines.joinToString("\n") + (brief.fact?.let { "\n\nDid you know? $it" } ?: "")
    }
}
