package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import kotlin.math.abs

/** What a prediction was about. Rows from before 2026-09-24 carry no kind and were all places. */
object PredictionKind {
    const val PLACE = "place"
    const val DEPARTURE = "departure"
    const val ARRIVAL = "arrival"
    const val ACTIVITY = "activity"
    const val ATTENDANCE = "attendance"
}

/**
 * A prediction event to write: CREATED, CONFIRMED or WRONG, with its context.
 * [offsetMs] orders entries written in one tick — a new guess lands after the
 * verdict on the old one, so the verdict can never be read as judging it.
 */
data class LedgerEntry(val type: String, val refId: String, val context: Map<String, Any?>, val offsetMs: Long = 0)

/** How one kind of prediction has fared. */
data class Accuracy(val kind: String, val right: Int, val total: Int, val meanErrorMinutes: Int?) {
    val rate: Double get() = if (total == 0) 0.0 else right.toDouble() / total
}

/**
 * Predictions are made, then judged against what happened (§5, §27) —
 * PREDICTION_CREATED → PREDICTION_CONFIRMED / PREDICTION_WRONG — so every
 * kind's accuracy is measurable and a prediction never touches a fact.
 *
 * The worker used to keep one loop for places, reading "the last prediction"
 * as a place; a second kind of prediction would have been judged as one. Now
 * each entry names its kind and each kind is judged by its own rule. Pure.
 */
object PredictionLedger {
    /** Time predictions within this many minutes of reality are right. */
    const val TIME_TOLERANCE_MIN = 10

    fun kindOf(row: EventRow): String = EventFields.string(row, "kind") ?: PredictionKind.PLACE

    private val VERDICTS = setOf(EventType.PREDICTION_CONFIRMED, EventType.PREDICTION_WRONG)

    /** The newest prediction of [kind] (about [refId], when given) that has not been judged yet. */
    fun open(log: List<EventRow>, kind: String, refId: String? = null): EventRow? {
        val mine = log.filter { kindOf(it) == kind && (refId == null || it.refId == refId || EventFields.string(it, "about") == refId) }.sortedBy { it.at }
        val last = mine.lastOrNull { it.type == EventType.PREDICTION_CREATED } ?: return null
        // Strictly after: a verdict written in the same tick judged the guess before this one.
        val judged = mine.any { it.type in VERDICTS && it.at > last.at && (refId == null || EventFields.string(it, "about") == (EventFields.string(last, "about") ?: last.refId)) }
        return if (judged) null else last
    }

    // --- places ------------------------------------------------------------------------

    /**
     * One tick of the next-place loop: judge the standing guess when the place
     * changes, and make a new guess when none stands. [guess] is the
     * predictor's answer from the new place (the caller computes it only when asked).
     */
    fun placeStep(log: List<EventRow>, previousPlace: String?, place: String?, guess: () -> Predictor.PlacePrediction?): List<LedgerEntry> {
        if (place == null) return emptyList()
        val out = mutableListOf<LedgerEntry>()
        val standing = open(log, PredictionKind.PLACE)
        val moved = previousPlace != place
        if (standing != null && moved) {
            val predicted = standing.refId ?: ""
            val right = Predictor.wasCorrect(predicted, place)
            out += LedgerEntry(if (right) EventType.PREDICTION_CONFIRMED else EventType.PREDICTION_WRONG, place, scored(mapOf("kind" to PredictionKind.PLACE, "predicted" to predicted, "actual" to place), standing, right))
        }
        if (standing == null || moved) {
            guess()?.takeIf { !it.place.equals(place, ignoreCase = true) }?.let { g ->
                out += LedgerEntry(EventType.PREDICTION_CREATED, g.place, mapOf("kind" to PredictionKind.PLACE, "from" to place, "confidence" to g.confidence, "samples" to g.samples), offsetMs = 1)
            }
        }
        return out
    }

    // --- the next activity ------------------------------------------------------------------

    /**
     * One tick of the next-activity loop: the standing guess was made after a
     * session that began at "after"; once a later session has begun, it is
     * judged by that session's kind, and a new guess is made from it.
     */
    fun activityStep(log: List<EventRow>, latest: Session?, guess: () -> ActivityForecast?): List<LedgerEntry> {
        if (latest == null) return emptyList()
        val out = mutableListOf<LedgerEntry>()
        val standing = open(log, PredictionKind.ACTIVITY)
        val after = standing?.let { EventFields.long(it, "after") }
        val begun = standing != null && after != null && latest.start > after
        if (standing != null && begun) {
            val right = standing.refId == latest.token
            out += LedgerEntry(if (right) EventType.PREDICTION_CONFIRMED else EventType.PREDICTION_WRONG, latest.token, scored(mapOf("kind" to PredictionKind.ACTIVITY, "predicted" to standing.refId, "actual" to latest.token), standing, right))
        }
        if (standing == null || begun) {
            guess()?.let { g ->
                out += LedgerEntry(
                    EventType.PREDICTION_CREATED, g.token,
                    mapOf("kind" to PredictionKind.ACTIVITY, "after" to latest.start, "from" to latest.token, "confidence" to g.confidence, "samples" to g.samples),
                    offsetMs = 1,
                )
            }
        }
        return out
    }

    // --- a class's departure and arrival -------------------------------------------------

    /**
     * The class's two time predictions, as its state moves. On entering
     * PREPARE: when he will set off. On setting off (TRAVELLING): judge that,
     * and predict the arrival. On arriving (ARRIVED / IN_CLASS): judge the
     * arrival, by [arrivedAt] when the place log saw it, else now.
     */
    fun classStep(event: ClassEvent, enteredState: ClassState?, log: List<EventRow>, nowMs: Long, arrivedAt: Long? = null, departedAt: Long? = null): List<LedgerEntry> {
        if (enteredState == null) return emptyList()
        val out = mutableListOf<LedgerEntry>()
        fun made(kind: String) = log.any { it.type == EventType.PREDICTION_CREATED && kindOf(it) == kind && EventFields.string(it, "about") == event.id }
        when (enteredState) {
            ClassState.PREPARE, ClassState.LEAVE_NOW -> {
                val f = Forecasts.departure(event)
                if (f != null && !made(PredictionKind.DEPARTURE)) {
                    out += created(PredictionKind.DEPARTURE, event.id, f)
                }
                // Whether he makes it at all, from how that unit's classes went: judged by the
                // class's own outcome (attendanceVerdicts), so the forecast earns or loses trust.
                event.attendance?.takeIf { !made(PredictionKind.ATTENDANCE) }?.let { a ->
                    out +=
                        LedgerEntry(
                            EventType.PREDICTION_CREATED,
                            event.id,
                            mapOf("kind" to PredictionKind.ATTENDANCE, "about" to event.id, "p" to a.value, "expected" to if (a.value >= 0.5) "attends" else "misses", "confidence" to a.confidence, "samples" to a.samples),
                            offsetMs = 2,
                        )
                }
            }
            ClassState.TRAVELLING -> {
                // The refined departure (Forecasts.leftAt) when the worker has it, not the tick that noticed.
                val departed = departedAt ?: event.departedAt ?: nowMs
                open(log, PredictionKind.DEPARTURE, event.id)?.let { out += judge(it, PredictionKind.DEPARTURE, event.id, departed) }
                val eta = Forecasts.arrival(event, departed)
                if (eta != null && !made(PredictionKind.ARRIVAL)) out += created(PredictionKind.ARRIVAL, event.id, eta).copy(offsetMs = 1)
            }
            ClassState.ARRIVED, ClassState.IN_CLASS -> {
                open(log, PredictionKind.ARRIVAL, event.id)?.let { out += judge(it, PredictionKind.ARRIVAL, event.id, arrivedAt ?: nowMs) }
            }
            else -> Unit
        }
        return out
    }

    private fun created(kind: String, about: String, f: Assessed<java.time.ZonedDateTime>): LedgerEntry =
        LedgerEntry(
            EventType.PREDICTION_CREATED,
            about,
            mapOf("kind" to kind, "about" to about, "expected" to f.value.toInstant().toEpochMilli(), "confidence" to f.confidence, "samples" to f.samples),
        )

    private fun judge(created: EventRow, kind: String, about: String, actual: Long): LedgerEntry {
        val expected = EventFields.long(created, "expected") ?: actual
        val error = ((actual - expected) / 60_000L).toInt()
        val right = abs(error) <= TIME_TOLERANCE_MIN
        return LedgerEntry(if (right) EventType.PREDICTION_CONFIRMED else EventType.PREDICTION_WRONG, about, mapOf("kind" to kind, "about" to about, "errorMin" to error))
    }

    /**
     * Each standing attendance forecast, judged once its class has an outcome: attended
     * (in class, completed) or not (missed, skipped). A class he said never happened is no
     * evidence either way and stays unjudged. [classStates] are CLASS_STATE rows.
     */
    fun attendanceVerdicts(log: List<EventRow>, classStates: List<EventRow>): List<LedgerEntry> {
        val judged = log.filter { it.type in VERDICTS && kindOf(it) == PredictionKind.ATTENDANCE }.mapNotNull { EventFields.string(it, "about") }.toSet()
        return log.filter { it.type == EventType.PREDICTION_CREATED && kindOf(it) == PredictionKind.ATTENDANCE }
            .mapNotNull { made ->
                val about = EventFields.string(made, "about") ?: made.refId ?: return@mapNotNull null
                if (about in judged) return@mapNotNull null
                val outcomes = classStates.filter { it.refId == about && it.at >= made.at }.mapNotNull { it.outcome }.toSet()
                val attended =
                    when {
                        "cancelled" in outcomes -> return@mapNotNull null
                        "in_class" in outcomes || "completed" in outcomes -> true
                        "missed" in outcomes || "skipped" in outcomes -> false
                        else -> return@mapNotNull null
                    }
                val expected = EventFields.string(made, "expected") == "attends"
                val p = EventFields.double(made, "p")
                LedgerEntry(
                    if (attended == expected) EventType.PREDICTION_CONFIRMED else EventType.PREDICTION_WRONG,
                    about,
                    mapOfNotNull("kind" to PredictionKind.ATTENDANCE, "about" to about, "actual" to if (attended) "attended" else "missed", "brier" to p?.let { (it - if (attended) 1.0 else 0.0).let { d -> d * d } }),
                )
            }
    }

    private fun mapOfNotNull(vararg pairs: Pair<String, Any?>): Map<String, Any?> = pairs.filter { it.second != null }.toMap()

    /** A verdict with the probability its guess was made with, and that guess's Brier score (2026-10-19). */
    private fun scored(fields: Map<String, Any?>, made: EventRow, right: Boolean): Map<String, Any?> {
        val p = EventFields.double(made, "confidence") ?: return fields
        val d = p - if (right) 1.0 else 0.0
        return fields + mapOf("p" to p, "brier" to d * d)
    }

    /**
     * How well a kind's probabilities have matched what happened (2026-10-19, Brian's pack, brief 04: "judge
     * predictions later using calibration and Brier score"). [brier] is the mean squared gap between the probability
     * said and the outcome (0 is perfect); [baseline] is the same score for always saying the kind's own hit rate, so
     * [skill] above 0 means the probabilities beat that. Only verdicts that carry their probability count.
     */
    data class Calibration(val kind: String, val n: Int, val brier: Double, val baseline: Double, val bins: List<Bin>) {
        val skill: Double get() = if (baseline <= 0.0) 0.0 else 1.0 - brier / baseline

        /** Guesses said with probabilities in [from, to): how many, the mean said, and how often right. */
        data class Bin(val from: Double, val to: Double, val n: Int, val said: Double, val right: Double)
    }

    fun calibration(log: List<EventRow>): List<Calibration> =
        log.filter { it.type in VERDICTS && EventFields.double(it, "p") != null }
            .groupBy { kindOf(it) }
            .map { (kind, rows) ->
                val pairs = rows.map { EventFields.double(it, "p")!! to if (it.type == EventType.PREDICTION_CONFIRMED) 1.0 else 0.0 }
                val brier = pairs.sumOf { (p, o) -> (p - o) * (p - o) } / pairs.size
                val rate = pairs.sumOf { it.second } / pairs.size
                val bins =
                    (0 until 5).mapNotNull { i ->
                        val from = i * 0.2
                        val to = from + 0.2
                        val inBin = pairs.filter { (p, _) -> p >= from && (p < to || (i == 4 && p <= 1.0)) }
                        if (inBin.isEmpty()) null else Calibration.Bin(from, to, inBin.size, inBin.sumOf { it.first } / inBin.size, inBin.sumOf { it.second } / inBin.size)
                    }
                Calibration(kind, pairs.size, brier, rate * (1 - rate), bins)
            }
            .sortedBy { it.kind }

    // --- how each kind has done -----------------------------------------------------------

    fun accuracy(log: List<EventRow>): List<Accuracy> =
        log.filter { it.type in VERDICTS }
            .groupBy { kindOf(it) }
            .map { (kind, rows) ->
                val errors = rows.mapNotNull { EventFields.long(it, "errorMin")?.toInt() }
                Accuracy(kind, rows.count { it.type == EventType.PREDICTION_CONFIRMED }, rows.size, errors.takeIf { it.isNotEmpty() }?.let { e -> TravelTimeEstimator.median(e.map { abs(it) }) })
            }
            .sortedBy { it.kind }
}
