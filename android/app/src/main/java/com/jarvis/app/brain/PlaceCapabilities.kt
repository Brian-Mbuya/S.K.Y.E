package com.jarvis.app.brain

import java.util.Locale

/** What he could be doing, as the planner places it: the kinds a place allows or forbids. */
enum class Doing { STUDY, DEEP_WORK, GYM, ERRANDS, REST, WORSHIP, CLASS, MEAL }

/**
 * What each kind of place is for (2026-10-07, Milestone 1). One table instead of `if (place ==
 * CHURCH)` scattered through the planner: at church there is no revision, no gym and no deep work;
 * the library is for study and not the gym; the lecture hall is for the class and nothing competing;
 * home and the hostel are for study, rest and the personal things; in town and at the market,
 * errands — study is not assumed.
 *
 * A place Jarvis cannot read a kind into (a friend's house, a custom name) forbids nothing: not
 * knowing is not a reason to move his plan.
 */
object PlaceCapabilities {
    private val ALLOWED: Map<String, Set<Doing>> =
        mapOf(
            "CHURCH" to setOf(Doing.WORSHIP, Doing.REST),
            "LIBRARY" to setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.REST),
            "GYM" to setOf(Doing.GYM, Doing.REST),
            "LECTURE_HALL" to setOf(Doing.CLASS),
            "CAMPUS" to setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.CLASS, Doing.MEAL, Doing.ERRANDS, Doing.REST),
            "HOME" to setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.REST, Doing.MEAL, Doing.ERRANDS),
            "HOSTEL" to setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.REST, Doing.MEAL, Doing.ERRANDS),
            "TOWN" to setOf(Doing.ERRANDS, Doing.MEAL),
            "MARKET" to setOf(Doing.ERRANDS, Doing.MEAL),
        )

    /** The kind of [place]: itself when it is one of the known kinds, else what its name says ("PCEA_CHUKA_PARISH" → CHURCH). */
    fun kindOf(place: String?): String? {
        val p = place?.uppercase(Locale.ROOT)?.trim() ?: return null
        if (p in ALLOWED) return p
        return PlaceKinds.kindOfName(p)
    }

    /** What [place] allows; null when its kind is not known (nothing is forbidden then). */
    fun allowed(place: String?): Set<Doing>? = kindOf(place)?.let { ALLOWED[it] }

    fun forbids(place: String?, doing: Doing): Boolean = allowed(place)?.let { doing !in it } ?: false

    /** What a planned block is, for the table above; null for what no place forbids (sleep, a point in the day). */
    fun doingOf(blockKey: String): Doing? =
        when {
            blockKey == "revision" -> Doing.STUDY
            blockKey == "gym" -> Doing.GYM
            blockKey.startsWith("chore:") -> Doing.ERRANDS
            blockKey in setOf("breakfast", "lunch", "supper") -> Doing.MEAL
            else -> null
        }

    /** Two places are the same for a commitment when they are the same kind (CHURCH and "PCEA Chuka Parish"). */
    fun samePlace(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        if (a.equals(b, ignoreCase = true)) return true
        val ka = kindOf(a)
        return ka != null && ka == kindOf(b)
    }
}
