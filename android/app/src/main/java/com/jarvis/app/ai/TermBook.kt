package com.jarvis.app.ai

import android.content.Context
import android.util.Log
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.Announced
import com.jarvis.app.brain.MessageReader
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/**
 * What the names in his world are (2026-11-03, Brian: "does the ai even know what rotaract is … or are you still spoon
 * feeding her?"). Once a day the names Skye meets (his weekly blocks, the groups he hears from most) go to the Dell, which
 * looks each one up on the web by the term alone (`POST /knowledge/terms`); the answers are kept here, and the message
 * reader's context says what a chat's club is ([ChatContext.Pack.about]). Never a line of a message, never a person's name
 * from a one-to-one chat.
 */
object TermBook {
    private const val TAG = "JarvisTerms"
    private const val PREFS = "jarvis_terms"
    private const val DAY_MS = 24 * 60 * 60_000L
    private const val RETRY_MS = 60 * 60_000L

    /**
     * The names to ask about: his weekly blocks, and the short names of the groups he heard from most this week, when
     * they name an organisation (2026-11-03, the first run on his phone: "Friends" came back as the sitcom and
     * "Daniel's family" as a murder case). Only a club, a society, a fellowship, or an acronym-led name ("GDG Chuka",
     * "AIESEC") goes; never a family's or a person's name, never a plain word.
     */
    fun terms(weekly: List<String>, groups: List<String>): List<String> =
        (weekly + groups.groupingBy { it }.eachCount().filterValues { it >= 3 }.entries.sortedByDescending { it.value }.map { it.key })
            .map { it.trim() }
            .filter { it.length in 3..40 && !Announced.isClassGroup(it) && !Regex("""\d{5,}|@""").containsMatchIn(it) && organisation(it) }
            .distinctBy { it.lowercase() }
            .take(10)

    private val ORG = Regex("""(?i)\b(rotaract|rotary|aiesec|gdg|club|society|fellowship|association|union|ministry|chapter|foundation|org)\b""")
    private val PERSONAL = Regex("""(?i)'s\b|\b(family|fam|friends|squad|boys|girls|residents|mum|dad|bro|sis)\b""")

    /** A name that is an organisation, not a family, a person or a word: an org word, or a leading acronym of 3–6 capitals. */
    fun organisation(name: String): Boolean =
        !PERSONAL.containsMatchIn(name) && (ORG.containsMatchIn(name) || Regex("""^[A-Z]{3,6}\b""").containsMatchIn(name))

    /** Ask the Dell about today's names, once a day; what it knew is kept. Quiet on any failure (an old Dell has no route). */
    suspend fun refresh(app: JarvisApp, nowMs: Long = System.currentTimeMillis()) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Once a day when it worked; after a failure (the Dell off, or without the route yet) again in an hour, not a day.
        if (nowMs - p.getLong("ok_at2", 0L) < DAY_MS || nowMs - p.getLong("tried_at2", 0L) < RETRY_MS) return
        // "known" from before the filters (a sitcom, a murder case) is dropped; the "2" keys ask again at once.
        p.edit().remove("known").putLong("tried_at2", nowMs).apply()
        val c = app.container
        val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return
        val weekly = runCatching { c.sensors.routine.first().weekly.map { it.name } }.getOrDefault(emptyList())
        val groups = runCatching { c.messages.since(nowMs - 7 * DAY_MS).filter { it.group }.map { MessageReader.shortName(it.convoTitle) } }.getOrDefault(emptyList())
        val ask = terms(weekly, groups)
        if (ask.isEmpty()) return
        val got = runCatching { c.api(c.settings.baseUrl.first()).lookUpTerms("Bearer $token", com.jarvis.app.data.remote.TermsIn(ask)) }
            .onFailure { Log.i(TAG, "terms: ${it.javaClass.simpleName}") }.getOrNull() ?: return
        val all = runCatching { JSONObject(p.getString("known2", "{}")!!) }.getOrDefault(JSONObject())
        got.filter { it.summary.isNotBlank() && organisation(it.term) }.forEach { all.put(it.term, JSONObject().put("s", it.summary.take(300)).put("src", it.source)) }
        p.edit().putString("known2", all.toString()).putLong("ok_at2", nowMs).apply()
        Log.i(TAG, "terms: asked ${ask.size}, known ${got.count { it.summary.isNotBlank() }}")
    }

    /** "Rotaract: a Rotary-sponsored service club …" for the known name a chat's title holds, or null. */
    fun about(context: Context, chat: String): String? {
        val all = runCatching { JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("known2", "{}")!!) }.getOrNull() ?: return null
        val low = chat.lowercase()
        // Kept before the filters (563's first run): a family's chat or a list of meanings is never said.
        return all.keys().asSequence()
            .filter { organisation(it) && !all.getJSONObject(it).optString("s").contains("may refer to", ignoreCase = true) }
            .firstOrNull { Regex("""\b${Regex.escape(it.lowercase())}\b""").containsMatchIn(low) }
            ?.let { k -> "$k: ${all.getJSONObject(k).optString("s").substringBefore(". ").take(160)}." }
    }
}
