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

    /** The names to ask about: his weekly blocks, and the short names of the groups he heard from most this week. */
    fun terms(weekly: List<String>, groups: List<String>): List<String> =
        (weekly + groups.groupingBy { it }.eachCount().filterValues { it >= 3 }.entries.sortedByDescending { it.value }.map { it.key })
            .map { it.trim() }
            .filter { it.length in 3..40 && !Announced.isClassGroup(it) && !Regex("""\d{5,}|@""").containsMatchIn(it) }
            .distinctBy { it.lowercase() }
            .take(10)

    /** Ask the Dell about today's names, once a day; what it knew is kept. Quiet on any failure (an old Dell has no route). */
    suspend fun refresh(app: JarvisApp, nowMs: Long = System.currentTimeMillis()) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (nowMs - p.getLong("at", 0L) < DAY_MS) return
        p.edit().putLong("at", nowMs).apply()
        val c = app.container
        val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return
        val weekly = runCatching { c.sensors.routine.first().weekly.map { it.name } }.getOrDefault(emptyList())
        val groups = runCatching { c.messages.since(nowMs - 7 * DAY_MS).filter { it.group }.map { MessageReader.shortName(it.convoTitle) } }.getOrDefault(emptyList())
        val ask = terms(weekly, groups)
        if (ask.isEmpty()) return
        val got = runCatching { c.api(c.settings.baseUrl.first()).lookUpTerms("Bearer $token", com.jarvis.app.data.remote.TermsIn(ask)) }
            .onFailure { Log.i(TAG, "terms: ${it.javaClass.simpleName}") }.getOrNull() ?: return
        val all = runCatching { JSONObject(p.getString("known", "{}")!!) }.getOrDefault(JSONObject())
        got.filter { it.summary.isNotBlank() }.forEach { all.put(it.term, JSONObject().put("s", it.summary.take(300)).put("src", it.source)) }
        p.edit().putString("known", all.toString()).apply()
        Log.i(TAG, "terms: asked ${ask.size}, known ${got.count { it.summary.isNotBlank() }}")
    }

    /** "Rotaract: a Rotary-sponsored service club …" for the known name a chat's title holds, or null. */
    fun about(context: Context, chat: String): String? {
        val all = runCatching { JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("known", "{}")!!) }.getOrNull() ?: return null
        val low = chat.lowercase()
        return all.keys().asSequence().firstOrNull { Regex("""\b${Regex.escape(it.lowercase())}\b""").containsMatchIn(low) }
            ?.let { k -> "$k: ${all.getJSONObject(k).optString("s").substringBefore(". ").take(160)}." }
    }
}
