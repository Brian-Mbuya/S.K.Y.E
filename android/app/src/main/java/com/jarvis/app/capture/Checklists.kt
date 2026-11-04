package com.jarvis.app.capture

import android.content.Context
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * A task with steps (2026-10-13, Brian: "add a checklist option when creating a task"). Typed in the bar as
 * "pack for Nairobi: charger, ID, two shirts" (or one item a line), it is one task with its items under it; each is
 * ticked on the task's sheet, more can be added there, and the task reads "2/3" on the day. Kept on the phone by the
 * task's title, so a task the Dell gives a new id keeps its list.
 */
object Checklists {
    @Serializable
    data class Item(val text: String, val done: Boolean = false)

    private const val PREFS = "jarvis_checklists"
    private const val KEY = "lists"
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = MapSerializer(String.serializer(), ListSerializer(Item.serializer()))

    /** "title: a, b and c", "title:\n- a\n- b": the title and its items; null when the line is not a list. */
    fun parse(raw: String): Pair<String, List<String>>? {
        val text = raw.trim()
        val colon = Regex("""^([^:\n]{2,80}?)\s*:\s*(.+)$""", RegexOption.DOT_MATCHES_ALL).find(text) ?: return null
        val title = colon.groupValues[1].trim()
        // "10:30", "COSC 434: …" with no list after it, "reply to Kevin: …" are not lists.
        if (title.none { it.isLetter() } || Regex("""(?i)^(reply|text|tell|message|sms|email|note|remember)\b""").containsMatchIn(title)) return null
        val items =
            colon.groupValues[2]
                .split(Regex("""\n+|;|,|\s+and\s+(?=\S)"""))
                .map { it.trim().trimStart('-', '•', '*', '·', ' ').trim().trimEnd('.') }
                .filter { it.isNotBlank() && it.length <= 80 }
        return if (items.size >= 2) title to items.distinct().take(30) else null
    }

    private fun key(title: String) = title.trim().lowercase(Locale.ROOT)

    private fun all(context: Context): Map<String, List<Item>> =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.let { json.decodeFromString(ser, it) } }.getOrNull().orEmpty()

    private fun save(context: Context, map: Map<String, List<Item>>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.encodeToString(ser, map)).apply()
    }

    /** The tasks that have a list, by the lowercase key it is kept under. */
    fun titles(context: Context): Set<String> = all(context).keys

    fun of(context: Context, title: String): List<Item> = all(context)[key(title)].orEmpty()

    fun put(context: Context, title: String, items: List<String>) {
        save(context, all(context) + (key(title) to items.map { Item(it) }))
    }

    fun toggle(context: Context, title: String, index: Int) {
        val list = of(context, title).toMutableList()
        if (index !in list.indices) return
        list[index] = list[index].copy(done = !list[index].done)
        save(context, all(context) + (key(title) to list))
    }

    fun add(context: Context, title: String, item: String) {
        val text = item.trim().takeIf { it.isNotBlank() } ?: return
        save(context, all(context) + (key(title) to (of(context, title) + Item(text.take(80)))))
    }

    /** A renamed task keeps its list. */
    fun rename(context: Context, from: String, to: String) {
        val all = all(context)
        val list = all[key(from)] ?: return
        save(context, all - key(from) + (key(to) to list))
    }

    fun remove(context: Context, title: String) {
        save(context, all(context) - key(title))
    }

    /** "2/3" for a task's row, or null when it has no list. */
    fun progress(items: List<Item>): String? = items.takeIf { it.isNotEmpty() }?.let { "${it.count { i -> i.done }}/${it.size}" }
}
