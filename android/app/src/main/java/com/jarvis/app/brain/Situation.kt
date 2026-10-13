package com.jarvis.app.brain

import com.jarvis.app.sensors.WeeklyBlock
import java.time.ZonedDateTime

/** Something on his clock: a class, or one of his weekly blocks (church, Rotaract). */
data class Commitment(val name: String, val start: ZonedDateTime, val end: ZonedDateTime, val place: String?, val kind: String) {
    fun covers(t: ZonedDateTime): Boolean = !t.isBefore(start) && t.isBefore(end)
}

/**
 * What is happening, read *before* the day is planned (2026-10-07, Milestone 1). The plan used
 * to be fixed in phase 3 and the read of him made in phase 7, so at 13:05, still at church, the
 * revision planned for 13:00 went off: the planner had never been told where he was. Now the
 * plan is made from this.
 *
 * The pre-plan half comes from what needs no plan: where he is (and how sure, and how fresh),
 * the class state, his weekly commitment now, the one that just ended and whether he is still
 * there, a gym session under way. The post-plan half — the fused read (the Assessor needs the
 * plan for revision and gym), and what is likely next — is added when the context is assembled.
 */
data class Situation(
    val now: ZonedDateTime,
    val place: String?,
    /** The place's kind (CHURCH for "PCEA_CHUKA_PARISH"), or null when Jarvis cannot tell. */
    val placeKind: String?,
    val placeBasis: String?,
    /** How old the place reading is; a stale one forbids nothing. */
    val placeAgeMinutes: Long?,
    val classState: ClassState?,
    /** The commitment the clock is inside now. */
    val commitment: Commitment?,
    /** The commitment that ended in the last [SituationReader.OVERRUN_MINUTES]. */
    val justEnded: Commitment?,
    /** He is still at [justEnded]'s place. */
    val stillThere: Boolean,
    val gymLive: Boolean,
    /** What holds his time now, in words; null when nothing known does. */
    val occupiedBy: String?,
    val assessment: Assessment? = null,
    val nextPlace: String? = null,
    val nextActivity: String? = null,
) {
    /** The place forbids [doing] (no revision at church); a stale or unknown place forbids nothing. */
    fun forbids(doing: Doing): Boolean = placeFresh && PlaceCapabilities.forbids(place, doing)

    val placeFresh: Boolean get() = place != null && (placeAgeMinutes ?: Long.MAX_VALUE) <= SituationReader.PLACE_FRESH_MINUTES

    /**
     * Free for flexible work: nothing known holds him, and Jarvis knows what he is doing.
     * An activity Jarvis cannot read is not free time (it used to count as AVAILABLE).
     */
    val freeForFlexible: Boolean
        get() = occupiedBy == null && assessment?.availability?.value == Availability.AVAILABLE

    /** One line for WHY and for the on-phone brain. */
    fun line(): String =
        buildList {
            add(place?.let { "at ${label(it)}" + (placeKind?.takeIf { k -> !k.equals(it, ignoreCase = true) }?.let { k -> " (${label(k)})" } ?: "") } ?: "place unknown")
            occupiedBy?.let { add(it) }
            assessment?.let { add("${label(it.activity.value.name)}, ${label(it.availability.value.name)}") }
        }.joinToString("; ")

    private fun label(s: String) = s.lowercase().replace('_', ' ')
}

object SituationReader {
    /** How long after a commitment ends being still at its place counts as it running over. */
    const val OVERRUN_MINUTES = 90L

    /** A place older than this is history, not where he is. */
    const val PLACE_FRESH_MINUTES = 45L

    /** How far ahead a "still there" or "not here" holds the flexible blocks before the next look. */
    const val HOLD_MINUTES = 15L

    /** The flexible kinds a place can push. */
    private val FLEXIBLE = setOf(Doing.STUDY, Doing.ERRANDS)

    fun read(
        now: ZonedDateTime,
        place: String?,
        placeBasis: String?,
        placeAtMs: Long?,
        weekly: List<WeeklyBlock>,
        classes: List<ScheduleEngine.Slot>,
        classState: ClassState?,
        gymLive: Boolean,
    ): Situation {
        val nowMs = now.toInstant().toEpochMilli()
        val age = placeAtMs?.let { ((nowMs - it) / 60_000L).coerceAtLeast(0) }
        val today = now.toLocalDate()
        val todays =
            weekly.filter { it.day == now.dayOfWeek && it.end.isAfter(it.start) }
                .map { Commitment(it.name, today.atTime(it.start).atZone(now.zone), today.atTime(it.end).atZone(now.zone), it.place, "weekly") } +
                classes.map { Commitment(it.code, it.start, it.end, "LECTURE_HALL", "class") }
        val commitment = todays.firstOrNull { it.covers(now) }
        val justEnded =
            todays.filter { !it.end.isAfter(now) && now.isBefore(it.end.plusMinutes(OVERRUN_MINUTES)) }.maxByOrNull { it.end }
        val fresh = place != null && (age ?: Long.MAX_VALUE) <= PLACE_FRESH_MINUTES
        val stillThere = justEnded != null && fresh && PlaceCapabilities.samePlace(place, justEnded.place)
        val occupiedBy =
            when {
                commitment != null && commitment.kind == "weekly" -> "${commitment.name} occupies this period (${clock(commitment.start)}–${clock(commitment.end)})"
                commitment != null -> "${commitment.name} is on (${clock(commitment.start)}–${clock(commitment.end)})"
                stillThere -> "still at ${justEnded!!.name.lowercase()} after it ended at ${clock(justEnded.end)}"
                gymLive -> "the gym session is still going"
                // His two study places are for studying (2026-10-13, Brian: "didn't i say hillside and library were for
                // studying so why did it say that i was free").
                fresh && StudyPlaces.isStudy(place) -> "studying at ${StudyPlaces.said(place!!)}"
                else -> null
            }
        return Situation(now, place, PlaceCapabilities.kindOf(place), placeBasis, age, classState, commitment, justEnded, stillThere, gymLive, occupiedBy)
    }

    /**
     * What the situation holds the flexible blocks for, in the planner's terms: a weekly
     * commitment in progress takes the clock; being still at one that ended keeps the next
     * blocks waiting until he leaves; a place that forbids a kind (revision at church, study at
     * the market) pushes that kind only.
     */
    fun occupied(s: Situation): List<AdaptivePlan.Occupied> =
        buildList {
            val now = s.now
            s.commitment?.takeIf { it.kind == "weekly" }?.let { add(AdaptivePlan.Occupied(it.start, it.end, "${it.name.lowercase()} occupies this period")) }
            if (s.stillThere) {
                val ended = s.justEnded!!
                add(AdaptivePlan.Occupied(ended.end, now.plusMinutes(HOLD_MINUTES), "you're still at ${ended.name.lowercase()}"))
            }
            if (s.placeFresh) {
                val forbidden = FLEXIBLE.filter { s.forbids(it) }.toSet()
                if (forbidden.isNotEmpty()) {
                    val where = (s.placeKind ?: s.place!!).lowercase().replace('_', ' ')
                    add(AdaptivePlan.Occupied(now.minusMinutes(1), now.plusMinutes(HOLD_MINUTES), "you're at $where — ${forbidden.joinToString(" or ") { what(it) }} waits", only = forbidden))
                }
            }
        }

    private fun what(d: Doing) = when (d) {
        Doing.STUDY -> "revision"
        Doing.ERRANDS -> "errands"
        else -> d.name.lowercase().replace('_', ' ')
    }

    private fun clock(t: ZonedDateTime) = "%02d:%02d".format(t.hour, t.minute)
}
