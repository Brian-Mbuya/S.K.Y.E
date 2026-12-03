package com.jarvis.app.brain

import android.content.Context
import org.json.JSONObject

/**
 * Where he is, from the access points around him (2026-11-04, Brian: "the location, mahn, location, can't we make it more
 * precise and update faster"). Indoors GPS is poor and a fix sits at ±100 m, but the library, the gym, Hillside and home
 * each have their own set of access points, seen whether or not the phone joins them. A place's set is learned while he
 * is held there, and later it names the place at once and better than a fix. The identifiers stay on the phone.
 */
// Place → access point → times seen there.
typealias WifiBook = Map<String, Map<String, Int>>

object WifiPrints {
    private const val PREFS = "jarvis_wifi_prints"
    private const val MAX_PER_PLACE = 40

    /** Seen this many times at a place before it counts: a passing phone's hotspot is seen once. */
    const val MIN_SEEN = 2

    /** Access points that must agree when the phone is joined to none of them. */
    const val MIN_OVERLAP = 3


    /** [book] with [seen] counted at [place]; the least seen go first past [MAX_PER_PLACE]. Pure. */
    fun learn(book: WifiBook, place: String, seen: Collection<String>): WifiBook {
        if (seen.isEmpty()) return book
        val now = book[place].orEmpty().toMutableMap()
        seen.forEach { now[it] = (now[it] ?: 0) + 1 }
        val kept = now.entries.sortedByDescending { it.value }.take(MAX_PER_PLACE).associate { it.key to it.value }
        return book + (place to kept)
    }

    /**
     * The place these access points say: the one he is joined to, when it belongs to only one place; else the place with
     * the most of [seen] (at least [MIN_OVERLAP], and clearly more than the next). Null when they do not settle it. Pure.
     */
    fun match(book: WifiBook, connected: String?, seen: Collection<String>): String? {
        fun known(place: String) = book[place].orEmpty().filterValues { it >= MIN_SEEN }.keys
        if (connected != null) book.keys.filter { connected in known(it) }.singleOrNull()?.let { return it }
        val scores = book.keys.map { it to known(it).count { b -> b in seen } }.filter { it.second >= MIN_OVERLAP }.sortedByDescending { it.second }
        val top = scores.firstOrNull() ?: return null
        // Clearly more than the next, not one more (2026-12-01: GYM, ROTARACT and HOSTEL, a few hundred metres apart and
        // sharing access points, swapped every 6-30 minutes on a one-point lead, and each swap was a gym visit).
        val next = scores.getOrNull(1)?.second ?: 0
        return top.first.takeIf { top.second >= 2 * next || top.second - next >= CLEAR_LEAD }
    }

    /** How many more agreeing access points the top place needs over the next when it is not twice as many. */
    const val CLEAR_LEAD = 4

    /** What the access points change: they beat a fix or a guess from history, never his word or a network he named. */
    // A sharp GPS fix in one of his places is where he is: the access points only say which part of it (the library within
    // campus), never another place across town (2026-12-02: at home with a ±19 m fix, the prints said HOSTEL for ten minutes,
    // and every such flip was a trip the learners counted).
    fun over(resolved: ResolvedPlace?, printed: String?, nowMs: Long): ResolvedPlace? =
        when {
            printed == null -> resolved
            resolved == null || resolved.basis == "history" -> ResolvedPlace(printed, "print", nowMs)
            resolved.basis == "spot" && PlaceAreas.area(resolved.place) == PlaceAreas.area(printed) -> ResolvedPlace(printed, "print", nowMs)
            else -> resolved
        }

    fun read(context: Context): WifiBook =
        runCatching {
            val o = JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("book", "{}")!!)
            o.keys().asSequence().associateWith { p -> o.getJSONObject(p).let { m -> m.keys().asSequence().associateWith { b -> m.getInt(b) } } }
        }.getOrDefault(emptyMap())

    fun write(context: Context, book: WifiBook) {
        val o = JSONObject()
        book.forEach { (p, m) -> o.put(p, JSONObject(m as Map<*, *>)) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("book", o.toString()).apply()
    }
}
