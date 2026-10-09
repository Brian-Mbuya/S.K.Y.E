package com.jarvis.app.brain

import com.jarvis.app.data.local.EventRow
import kotlin.math.abs

/**
 * When a kind of prediction keeps being wrong (dual brain M2, 2026-10-09). The ledger judged every
 * guess ([PredictionLedger]) but nothing listened: a next-place guess wrong ten times running still
 * steered the day's offers. Now three WRONG verdicts in a row raise a review — a background job
 * ([com.jarvis.app.cognition.Cognition]) — that writes down what went wrong and puts that kind on
 * probation: it is still made and judged, but nothing acts on it until it is right twice running.
 * Pure, deterministic, no model: the finding is arithmetic over the ledger's own rows.
 */
object PredictionReview {
    /** WRONG verdicts in a row that raise a review. */
    const val STREAK = 3

    /** CONFIRMED verdicts in a row, after the review, that lift probation. */
    const val CLEAR = 2

    private val VERDICTS = setOf(EventType.PREDICTION_CONFIRMED, EventType.PREDICTION_WRONG)

    /** What the review found, in a few words, and the evidence it rests on. */
    data class Finding(val kind: String, val wrong: Int, val text: String, val since: Long)

    private fun verdicts(log: List<EventRow>, kind: String) = log.filter { it.type in VERDICTS && PredictionLedger.kindOf(it) == kind }.sortedBy { it.at }

    private fun reviews(log: List<EventRow>, kind: String) = log.filter { it.type == EventType.PREDICTION_REVIEWED && it.refId == kind }.sortedBy { it.at }

    /**
     * The kinds whose last [STREAK] verdicts are all WRONG and not yet reviewed (no review since the
     * first of them), with the time of that first wrong one — the key a review job is made under.
     */
    fun due(log: List<EventRow>): List<Pair<String, Long>> =
        log.filter { it.type in VERDICTS }.map { PredictionLedger.kindOf(it) }.distinct().sorted().mapNotNull { kind ->
            val last = verdicts(log, kind).takeLast(STREAK)
            if (last.size < STREAK || last.any { it.type != EventType.PREDICTION_WRONG }) return@mapNotNull null
            val since = last.first().at
            if (reviews(log, kind).any { it.at >= since }) null else kind to since
        }

    /** The review itself: what the wrong ones have in common. */
    fun review(log: List<EventRow>, kind: String, since: Long): Finding {
        val wrong = verdicts(log, kind).filter { it.at >= since && it.type == EventType.PREDICTION_WRONG }
        val text =
            when (kind) {
                PredictionKind.DEPARTURE, PredictionKind.ARRIVAL -> {
                    val errors = wrong.mapNotNull { EventFields.long(it, "errorMin")?.toInt() }
                    val median = errors.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
                    val what = if (kind == PredictionKind.DEPARTURE) "set off" else "got there"
                    when {
                        median == null -> "${wrong.size} wrong in a row"
                        median > 0 -> "you $what about ${abs(median)} min later than predicted, ${wrong.size} times running"
                        else -> "you $what about ${abs(median)} min earlier than predicted, ${wrong.size} times running"
                    }
                }
                PredictionKind.ATTENDANCE -> {
                    val missed = wrong.count { EventFields.string(it, "actual") == "missed" }
                    if (missed * 2 >= wrong.size) "predicted you'd attend, you missed ($missed of ${wrong.size})" else "predicted you'd miss, you went (${wrong.size - missed} of ${wrong.size})"
                }
                else -> {
                    // Places and activities: the confusion that repeats.
                    val pairs = wrong.map { (EventFields.string(it, "predicted") ?: "?").lowercase().replace('_', ' ') to (EventFields.string(it, "actual") ?: it.refId ?: "?").lowercase().replace('_', ' ') }
                    val (top, n) = pairs.groupingBy { it }.eachCount().maxByOrNull { it.value }?.toPair() ?: (("?" to "?") to 0)
                    if (n >= 2) "predicted ${top.first}, it was ${top.second} ($n of ${wrong.size})" else "${wrong.size} different misses in a row"
                }
            }
        return Finding(kind, wrong.size, text, since)
    }

    /** The context a review is logged with: its finding, read back by [onProbation] and the screens. */
    fun logged(f: Finding): Map<String, Any?> = mapOf("kind" to f.kind, "wrong" to f.wrong, "finding" to f.text, "since" to f.since)

    /**
     * The kinds on probation now: reviewed, and not right [CLEAR] times running since. While on
     * probation a prediction is still made and judged, but steers nothing.
     */
    fun onProbation(log: List<EventRow>): Set<String> =
        log.filter { it.type == EventType.PREDICTION_REVIEWED }.mapNotNull { it.refId }.distinct().filter { kind ->
            val reviewed = reviews(log, kind).last().at
            val after = verdicts(log, kind).filter { it.at > reviewed }
            after.takeLast(CLEAR).let { it.size < CLEAR || it.any { v -> v.type != EventType.PREDICTION_CONFIRMED } }
        }.toSet()
}
