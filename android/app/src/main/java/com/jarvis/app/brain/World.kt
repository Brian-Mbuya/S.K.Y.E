package com.jarvis.app.brain

import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Common sense about the places of his life (2026-10-11, Brian: "enhance the model so they know what
 * real world stuff is, like church and campus and so on … so intelligent that it seems that the phone
 * is a person"). What a person knows without being told: a church is for worship and a service is
 * silent; the library is quiet study; at the gym a racing pulse is the point; money goes at the market;
 * a hospital visit outranks everything; the stage means a journey is starting.
 *
 * One table, read by the planner ([PlaceCapabilities]), the namers ([PlaceKinds], the map), the
 * quiet phone ([quiet]) and every brain's briefing ([read]). Not knowing a place is never a reason to
 * move his plan: an unknown kind forbids nothing and reads as nothing.
 */
object World {
    data class Kind(
        val key: String,
        /** How a person says he is there: "At church", "On campus". */
        val at: String,
        /** What he is most likely doing there, unless his day says something sharper. */
        val doing: String,
        /** What the planner may put there. */
        val allows: Set<Doing>,
        /** The phone keeps quiet while he is there: no ringing, the wrist says it instead. */
        val quiet: Boolean = false,
        /** Money is usually spent here. */
        val spends: Boolean = false,
        /** What usually comes after, as a person would expect it. */
        val after: String? = null,
        /** A high heart rate is expected here, not a worry. */
        val exertion: Boolean = false,
        /** How far from the map's point of it he can be and still be there, in metres. */
        val reachM: Int = 60,
    )

    val KINDS: List<Kind> =
        listOf(
            Kind("HOME", "At home", "at home", setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.REST, Doing.MEAL, Doing.ERRANDS)),
            Kind("HOSTEL", "At the hostel", "at the hostel", setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.REST, Doing.MEAL, Doing.ERRANDS)),
            Kind(
                "CAMPUS", "On campus", "on campus between classes",
                setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.CLASS, Doing.MEAL, Doing.ERRANDS, Doing.REST), reachM = 500,
            ),
            Kind("LECTURE_HALL", "In a lecture hall", "in class", setOf(Doing.CLASS), quiet = true),
            Kind("LIBRARY", "At the library", "studying", setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.REST), quiet = true),
            Kind("GYM", "At the gym", "working out", setOf(Doing.GYM, Doing.REST), after = "water and a proper meal", exertion = true),
            Kind("CHURCH", "At church", "at church", setOf(Doing.WORSHIP, Doing.REST), quiet = true, after = "lunch"),
            Kind("MARKET", "At the market", "shopping", setOf(Doing.ERRANDS, Doing.MEAL), spends = true),
            Kind("TOWN", "In town", "running errands", setOf(Doing.ERRANDS, Doing.MEAL), spends = true),
            Kind("HOSPITAL", "At a hospital or clinic", "seeing to his health, or someone's", setOf(Doing.REST), quiet = true, reachM = 80),
            Kind("EATERY", "Eating out", "having a meal", setOf(Doing.MEAL, Doing.REST), spends = true, reachM = 30),
            Kind("STAGE", "At the stage", "about to travel", setOf(Doing.ERRANDS), spends = true, reachM = 50),
            Kind("FIELD", "At the sports ground", "at a game or training", setOf(Doing.GYM, Doing.REST), exertion = true, reachM = 80),
        )

    private val BY_KEY = KINDS.associateBy { it.key }

    /** Every kind he can file a place under, in the order Settings shows them. */
    val PICKABLE: List<String> = KINDS.map { it.key }

    /** The kind of [place]: the kind itself, or what its name says ("PCEA_CHUKA_PARISH" → CHURCH). */
    fun kind(place: String?): Kind? {
        val p = place?.uppercase(Locale.ROOT)?.trim() ?: return null
        return BY_KEY[p] ?: PlaceKinds.kindOfName(p)?.let { BY_KEY[it] }
    }

    fun isKind(key: String): Boolean = key.uppercase(Locale.ROOT) in BY_KEY

    /** Sunday morning at church is the service, whether or not he wrote it down. */
    fun inService(now: ZonedDateTime): Boolean = now.dayOfWeek == DayOfWeek.SUNDAY && now.hour in 7..13

    /** What being where he is means right now: the line a person would say, and whether the phone keeps quiet. */
    data class Reading(val kind: Kind, val line: String, val quiet: Boolean)

    fun read(s: Situation): Reading? {
        if (!s.placeFresh) return null
        val k =
            kind(s.placeKind ?: s.place)
                // Hillside: his own study place, no kind on any map (2026-10-11).
                ?: s.place?.takeIf { StudyPlaces.isStudy(it) }?.let { Kind(it.uppercase(Locale.ROOT), "At ${StudyPlaces.said(it)}", "studying, at one of your two study places", setOf(Doing.STUDY, Doing.DEEP_WORK, Doing.REST)) }
                ?: return null
        val c = s.commitment
        val here = c != null && PlaceCapabilities.samePlace(c.place, k.key)
        val doing =
            when {
                // His own word for this hour wins: "in Church until 13:00".
                here && c != null -> "in ${if (c.kind == "class") c.name else c.name.lowercase(Locale.ROOT)} until ${clock(c.end)}"
                k.key == "CHURCH" && inService(s.now) -> "most likely in the Sunday service"
                k.key == "CAMPUS" && c?.kind == "class" -> "${c.name} is on until ${clock(c.end)}"
                s.gymLive && k.exertion -> "the session is under way"
                (k.key == "HOME" || k.key == "HOSTEL") && (s.now.hour >= 22 || s.now.hour < 5) -> "in for the night"
                else -> k.doing
            }
        val quiet = k.quiet
        val parts = mutableListOf("${k.at}: $doing")
        if (quiet) parts += "the phone keeps quiet"
        if (k.exertion) parts += "a high pulse is expected here"
        k.after?.let { parts += "$it usually follows" }
        return Reading(k, parts.joinToString("; ") + ".", quiet)
    }

    /** Quiet now because of where he is (class mode covers the timetable's own hours). */
    fun quiet(s: Situation?): Boolean = s?.let { read(it)?.quiet } ?: false

    private fun clock(t: ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)
}

/**
 * Where he studies (2026-10-11, Brian: "I kinda study in only two places, library and hillside, so work with
 * that info"). Being at either is being at revision; revision is never placed or offered anywhere else, and
 * a trip for it goes to the library unless he is at Hillside already.
 */
object StudyPlaces {
    val ALL = listOf("LIBRARY", "HILLSIDE")

    /** Places Skye learned he studies at ([Learner]): his answer, or half his time there in study apps. */
    @Volatile var learned: Set<String> = emptySet()

    fun isStudy(place: String?): Boolean = place != null && (ALL + learned).any { PlaceCapabilities.samePlace(place, it) }

    /** How a place is said: "Hillside", "the library". */
    fun said(place: String): String = if (PlaceCapabilities.samePlace(place, "LIBRARY")) "the library" else place.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}
