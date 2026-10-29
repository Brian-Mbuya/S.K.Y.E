package com.jarvis.app.ai

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What he is most interested in (2026-10-29, Brian: "add a way to show what am most interested in so it can keep me
 * informed about that but don't remove stuff am less interested in just don't mention it after I stop reacting to it").
 *
 * Each news topic keeps how often it was shown to him and how often he reacted (opened the news). A topic his chats talk
 * about starts warm; each reaction warms it, old reactions count for less (half-life 14 days). A topic shown
 * [QUIET_AFTER] times since he last reacted goes QUIET: kept, listed, never deleted, but left out of the brief until he
 * reacts to it again. Pure in [rank]; the file holds the counts, on the phone only.
 */
object Interests {
    private const val PREFS = "skye_interests"
    private const val KEY = "topics"
    const val QUIET_AFTER = 5
    private const val HALF_LIFE_MS = 14L * 24 * 3_600_000L
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Topic(val name: String, val shown: Int = 0, val sinceReacted: Int = 0, val reactions: List<Long> = emptyList())

    data class Ranked(val name: String, val score: Double, val quiet: Boolean)

    fun read(context: Context): Map<String, Topic> =
        runCatching { json.decodeFromString<List<Topic>>(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]")!!) }.getOrDefault(emptyList()).associateBy { it.name }

    private fun write(context: Context, all: Map<String, Topic>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Topic.serializer()), all.values.toList())).apply()
    }

    /** [names] were in the brief he was shown. */
    fun shown(context: Context, names: Collection<String>) {
        if (names.isEmpty()) return
        val all = read(context).toMutableMap()
        for (n in names) all[n] = (all[n] ?: Topic(n)).let { it.copy(shown = it.shown + 1, sinceReacted = it.sinceReacted + 1) }
        write(context, all)
    }

    /** He reacted to [names] (opened them), at [nowMs]. */
    fun reacted(context: Context, names: Collection<String>, nowMs: Long = System.currentTimeMillis()) {
        if (names.isEmpty()) return
        val all = read(context).toMutableMap()
        for (n in names) all[n] = (all[n] ?: Topic(n)).let { it.copy(sinceReacted = 0, reactions = (it.reactions + nowMs).takeLast(50)) }
        write(context, all)
    }

    /** Every topic his chats mention ([mentions]) or he has reacted to, by score; quiet ones last but still listed. */
    fun rank(mentions: Map<String, Int>, kept: Map<String, Topic>, nowMs: Long): List<Ranked> {
        val names = mentions.keys + kept.keys
        return names.map { n ->
            val t = kept[n]
            val warm = (t?.reactions.orEmpty()).sumOf { Math.pow(0.5, (nowMs - it).toDouble() / HALF_LIFE_MS) }
            val score = (mentions[n] ?: 0) * 0.2 + warm * 2.0
            Ranked(n, score, quiet = (t?.sinceReacted ?: 0) >= QUIET_AFTER)
        }.sortedWith(compareBy<Ranked> { it.quiet }.thenByDescending { it.score })
    }
}
