package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import java.time.Instant
import java.time.ZoneId

/**
 * What became of one thing Jarvis said (§8). Every interruption is an
 * experiment; this is its result, read from the event store — never asked
 * of him. Behaviour outranks taps: a charge warning he swiped away and then
 * acted on anyway *worked*.
 */
enum class Outcome {
    CREATED,
    /** Shown, and the window to judge it is still open. */
    SHOWN,
    /** He answered it: "I'm going", Done, Accept, Skip. */
    ACKNOWLEDGED,
    /** Nothing came of it within its window. */
    IGNORED,
    SNOOZED,
    DISMISSED,
    /** He did what it asked: left for class, put the phone on charge, put it down. */
    ACTED,
    /** The thing it was about happened: the class was attended. */
    COMPLETED,
    /** The thing it was about did not happen: the class was missed. */
    FAILED,
    /** Held back, or overtaken before it was ever said. */
    MADE_IRRELEVANT,
}

/** One interruption and what became of it. */
data class Episode(
    /** The intervention id ("class:COSC 434:2026-09-21") or the nudge's decision id. */
    val id: String,
    /** What kind of thing was said: "CLASS", "ROUTINE", "BUDGET", "NUDGE:CHARGE_NOW" … */
    val kind: String,
    /** The state it was said in (PREPARE, LEAVE_NOW, …), when there is one. */
    val status: String?,
    val at: Long,
    /** The local hour it was said in, 0–23. */
    val hour: Int,
    val daypart: Predictor.Daypart,
    /** The [AttentionState] name at the moment it was said, or "UNKNOWN" for rows from before it was recorded. */
    val attention: String,
    val outcome: Outcome,
    /** Shown → the first answer or act. */
    val latencyMs: Long?,
) {
    /** Did the interruption land? Null while undecided, or when it never reached him. */
    val landed: Boolean?
        get() =
            when (outcome) {
                Outcome.ACKNOWLEDGED, Outcome.ACTED, Outcome.COMPLETED -> true
                Outcome.IGNORED, Outcome.DISMISSED, Outcome.SNOOZED, Outcome.FAILED -> false
                Outcome.CREATED, Outcome.SHOWN, Outcome.MADE_IRRELEVANT -> null
            }
}

/**
 * The response model (§8, §9): from the event store, what became of each
 * interruption, and how often interruptions of a kind land in a given part
 * of the day and attention state. Nothing is hard-coded about *when* he
 * responds — "the gym heads-up lands at 07:15 but not at 06:30" is for the
 * log to say, and it says it only with enough samples.
 *
 * Pure Kotlin: the same log always yields the same numbers.
 */
object ResponseModel {
    /** A rate is not quoted on fewer episodes than this. */
    const val MIN_SAMPLES = 5

    /** The event types this reads; the caller loads these and passes them in. */
    val EVENT_TYPES =
        listOf(
            EventType.INTERVENTION_SHOWN, EventType.INTERVENTION_RESPONSE, EventType.INTERVENTION_SUPPRESSED,
            EventType.INTERVENTION_DEFERRED, EventType.CLASS_STATE, EventType.INTERVENTION_STATE, EventType.JARVIS_SPOKE,
            EventType.NOTIFICATION_DISMISSED, EventType.CHARGING_STARTED, EventType.SCREEN_OFF, EventType.BLOCK_JUDGED,
        )

    /** How long after being said an interruption can still be credited, by kind. */
    fun windowMs(kind: String): Long =
        when {
            kind == "CLASS" -> 3 * 60 * 60_000L
            kind == "ROUTINE" -> 2 * 60 * 60_000L
            // Revision happens in the evening, not within the hour.
            kind == "NUDGE:CAT_AT_RISK" -> 12 * 60 * 60_000L
            kind.startsWith("NUDGE:") -> 60 * 60_000L
            else -> 60 * 60_000L
        }

    /** "class:COSC 434:2026-09-21" → "CLASS". */
    fun kindOf(interventionId: String): String =
        when (interventionId.substringBefore(':')) {
            "class" -> "CLASS"
            "routine" -> "ROUTINE"
            "budget" -> "BUDGET"
            "brief" -> "BRIEF"
            "change" -> "CHANGE"
            "adjust" -> "ADJUST"
            // The day's offers and the body's notices learn their own land rates (M3, 2026-10-09).
            "suggest" -> "SUGGEST"
            "body" -> "BODY"
            else -> "OTHER"
        }

    /** Every interruption on record, with what became of it as of [nowMs]. */
    fun episodes(events: List<EventRow>, zone: ZoneId, nowMs: Long): List<Episode> {
        val sorted = events.sortedBy { it.at }
        val byRef = sorted.filter { it.refId != null }.groupBy { it.refId!! }
        val out = mutableListOf<Episode>()

        // --- interventions: one episode per time it was said -----------------------
        for ((id, rows) in byRef) {
            val shows = rows.filter { it.type == EventType.INTERVENTION_SHOWN }
            val kind = kindOf(id)
            shows.forEachIndexed { i, shown ->
                val until = minOf(shows.getOrNull(i + 1)?.at ?: Long.MAX_VALUE, shown.at + windowMs(kind))
                val after = rows.filter { it.at >= shown.at && it.at < until && it !== shown }
                out += episodeOf(id, kind, EventFields.string(shown, "status"), shown, after, until, zone, nowMs)
            }
            // Held back (not deferred — those come back and are said, or not, later).
            rows.filter { it.type == EventType.INTERVENTION_SUPPRESSED }.forEach { s ->
                out += Episode(id, kind, EventFields.string(s, "status"), s.at, hour(s.at, zone), daypart(s.at, zone), EventFields.string(s, "attention") ?: "UNKNOWN", Outcome.MADE_IRRELEVANT, null)
            }
        }

        // --- the phone's nudges ------------------------------------------------------
        val charges = sorted.filter { it.type == EventType.CHARGING_STARTED }.map { it.at }
        val screensOff = sorted.filter { it.type == EventType.SCREEN_OFF }.map { it.at }
        // A revision sitting, by the verdict's own start: the day is judged at its end, the sitting dated.
        val sittings =
            sorted
                .filter { it.type == EventType.BLOCK_JUDGED && EventFields.string(it, "seen") == "true" }
                .mapNotNull { EventFields.long(it, "startedAt") }
                .sorted()
        for (spoke in sorted.filter { it.type == EventType.JARVIS_SPOKE && it.refId != null }) {
            val action = EventFields.string(spoke, "action") ?: continue
            val kind = "NUDGE:$action"
            val until = spoke.at + windowMs(kind)
            val dismissal = byRef[spoke.refId!!]?.firstOrNull { it.type == EventType.NOTIFICATION_DISMISSED && it.at >= spoke.at }
            // Behaviour first: did the thing it asked for happen?
            val actedAt =
                when (action) {
                    "CHARGE_NOW", "CHARGE_OVERNIGHT", "CHARGE_BEFORE_LEAVING" -> charges.firstOrNull { it >= spoke.at && it < until }
                    "SLEEP_NOW", "WIND_DOWN", "TAKE_A_BREAK" -> screensOff.firstOrNull { it >= spoke.at && it < spoke.at + 20 * 60_000L }
                    "CAT_AT_RISK" -> sittings.firstOrNull { it >= spoke.at && it < until }
                    else -> null
                }
            val outcome =
                when {
                    actedAt != null -> Outcome.ACTED
                    dismissal != null -> Outcome.DISMISSED
                    nowMs >= until -> Outcome.IGNORED
                    else -> Outcome.SHOWN
                }
            val latency = (actedAt ?: dismissal?.at)?.let { it - spoke.at }
            out += Episode(spoke.refId, kind, null, spoke.at, hour(spoke.at, zone), daypart(spoke.at, zone), EventFields.string(spoke, "attention") ?: "UNKNOWN", outcome, latency)
        }
        return out.sortedBy { it.at }
    }

    private fun episodeOf(id: String, kind: String, status: String?, shown: EventRow, after: List<EventRow>, until: Long, zone: ZoneId, nowMs: Long): Episode {
        val answer = after.firstOrNull { it.type == EventType.INTERVENTION_RESPONSE }
        val response = answer?.outcome ?: answer?.let { EventFields.string(it, "response") }
        // What happened to the thing itself, by its own state log.
        val states = after.filter { it.type == EventType.CLASS_STATE || it.type == EventType.INTERVENTION_STATE }
        var acted: EventRow? = null
        var completed = false
        var failed = false
        for (s in states) {
            val state = EventFields.string(s, "state")
            when (kind) {
                "CLASS" -> {
                    if (acted == null && state in setOf(ClassState.TRAVELLING.name, ClassState.ARRIVED.name, ClassState.IN_CLASS.name)) acted = s
                    if (s.outcome == "in_class" || s.outcome == "completed") completed = true
                    if (s.outcome == "missed") failed = true
                }
                "ROUTINE" -> {
                    if (acted == null && (state == "STARTED" || s.outcome == "in_progress")) acted = s
                    if (s.outcome == "missed") failed = true
                }
            }
        }
        val outcome =
            when {
                completed -> Outcome.COMPLETED
                acted != null -> Outcome.ACTED
                failed -> Outcome.FAILED
                response == "snoozed" -> Outcome.SNOOZED
                response == "dismissed" -> Outcome.DISMISSED
                // Any other answer — going, done, accept, skip, keep — means it reached him.
                response != null -> Outcome.ACKNOWLEDGED
                nowMs >= until -> Outcome.IGNORED
                else -> Outcome.SHOWN
            }
        val latency = listOfNotNull(answer?.at, acted?.at).minOrNull()?.let { it - shown.at }
        return Episode(id, kind, status, shown.at, hour(shown.at, zone), daypart(shown.at, zone), EventFields.string(shown, "attention") ?: "UNKNOWN", outcome, latency)
    }

    private fun daypart(at: Long, zone: ZoneId): Predictor.Daypart = Predictor.daypart(Instant.ofEpochMilli(at).atZone(zone).toLocalTime())

    private fun hour(at: Long, zone: ZoneId): Int = Instant.ofEpochMilli(at).atZone(zone).hour

    /** Landed over judged, with the add-one prior, so three of three is not "certain". */
    fun rate(landed: Int, judged: Int): Double = (landed + 1.0) / (judged + 2.0)

    /**
     * How often [kind] lands now — the most specific scope with enough
     * evidence: this hour in this attention state, this hour, this part of
     * the day in this attention state, the attention state alone, the part of
     * the day. Null until [MIN_SAMPLES] judged episodes back one of them. The
     * hour scopes are what tell 06:30 from 07:15, once there is enough of both.
     */
    fun landRate(episodes: List<Episode>, kind: String, hour: Int, daypart: Predictor.Daypart, attention: AttentionState): Assessed<Double>? {
        val judged = episodes.filter { it.kind == kind && it.landed != null }
        val h = "%02d:00".format(hour)
        val scopes =
            listOf(
                judged.filter { it.hour == hour && it.attention == attention.name } to "around $h while ${label(attention)}",
                judged.filter { it.hour == hour } to "around $h",
                judged.filter { it.daypart == daypart && it.attention == attention.name } to "in the ${daypart.name.lowercase()} while ${label(attention)}",
                judged.filter { it.attention == attention.name } to "while ${label(attention)}",
                judged.filter { it.daypart == daypart } to "in the ${daypart.name.lowercase()}",
            )
        for ((rows, scope) in scopes) {
            if (rows.size < MIN_SAMPLES) continue
            val landed = rows.count { it.landed == true }
            return Assessed(
                rate(landed, rows.size),
                confidence = rows.size / (rows.size + 10.0),
                basis = Provenance.INFERRED,
                why = listOf("$landed of ${rows.size} ${kindLabel(kind)} landed $scope"),
                at = rows.maxOf { it.at },
                samples = rows.size,
            )
        }
        return null
    }

    /** Judged episodes of one kind, none landed, before the push for that kind stops. */
    const val NEVER_LANDS_MIN = 15

    /**
     * "0 of 27 landed" when [kind] has been judged at least [NEVER_LANDS_MIN] times in
     * [episodes] and never once landed; null otherwise. One landing brings the push back.
     */
    fun neverLands(episodes: List<Episode>, kind: String): String? {
        val judged = episodes.filter { it.kind == kind && it.landed != null }
        if (judged.size < NEVER_LANDS_MIN || judged.any { it.landed == true }) return null
        return "0 of ${judged.size} ${kindLabel(kind)} landed"
    }

    /** One line per kind with enough history: how often it lands, and when it lands best. */
    fun summary(episodes: List<Episode>): List<String> {
        val lines = mutableListOf<String>()
        for ((kind, rows) in episodes.filter { it.landed != null }.groupBy { it.kind }.entries.sortedByDescending { it.value.size }) {
            if (rows.size < MIN_SAMPLES) continue
            val landed = rows.count { it.landed == true }
            val best = bestHour(rows)
            val latency = rows.mapNotNull { it.latencyMs?.let { ms -> (ms / 60_000L).toInt() } }.takeIf { it.size >= 3 }?.let { TravelTimeEstimator.median(it) }
            lines +=
                buildString {
                    append("${kindLabel(kind).replaceFirstChar { it.uppercase() }}: $landed of ${rows.size} landed")
                    if (best != null) append(", best around ${"%02d:00".format(best.first)} (${best.second})")
                    if (latency != null) append(", answered in about $latency min")
                }
        }
        return lines
    }

    /**
     * The hour in which [rows] land best, as (hour, "4 of 5"), when at least
     * two hours each have [MIN_SAMPLES] — a best of one is not a comparison.
     */
    fun bestHour(rows: List<Episode>): Pair<Int, String>? {
        val hours = rows.filter { it.landed != null }.groupBy { it.hour }.filter { it.value.size >= MIN_SAMPLES }
        if (hours.size < 2) return null
        val (hour, r) = hours.maxByOrNull { (_, r) -> rate(r.count { it.landed == true }, r.size) } ?: return null
        return hour to "${r.count { it.landed == true }} of ${r.size}"
    }

    fun label(a: AttentionState): String = a.name.lowercase().replace('_', ' ')

    private fun kindLabel(kind: String): String =
        when {
            kind == "CLASS" -> "class alerts"
            kind == "ROUTINE" -> "gym alerts"
            kind == "BUDGET" -> "budget alerts"
            kind.startsWith("NUDGE:") -> kind.removePrefix("NUDGE:").lowercase().replace('_', ' ') + " nudges"
            else -> kind.lowercase() + " alerts"
        }
}
