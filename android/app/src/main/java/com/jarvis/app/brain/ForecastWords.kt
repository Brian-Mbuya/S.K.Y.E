package com.jarvis.app.brain

import java.util.Locale

/**
 * What a forecast's number means, said plainly (2026-10-19, Brian's pack, brief 04: "prediction probabilities that
 * don't communicate what he is likely to do"). A percentage always comes with what it is a chance of and how many
 * comparable times it rests on; under [WARM] of them it says "warming up" instead of a number that looks surer than it
 * is. A prediction is what he may do, never a plan or a fact, and its kind's calibration says whether its numbers have
 * been honest so far.
 */
object ForecastWords {
    /** Comparable times below which a forecast is not given a percentage. */
    const val WARM = 8

    private fun pct(c: Double) = "${(c * 100).toInt()}%"

    private fun name(token: String) = token.lowercase(Locale.ROOT).replace('_', ' ').replace("→", " then ")

    fun place(place: String, confidence: Double, samples: Int): String =
        if (samples < WARM) "warming up: seen $samples comparable time${if (samples == 1) "" else "s"}, too few to give a chance"
        else "${pct(confidence)} chance your next place is ${name(place)}, from $samples comparable times"

    fun activity(token: String, confidence: Double, samples: Int): String =
        if (samples < WARM) "warming up: seen $samples comparable time${if (samples == 1) "" else "s"}, too few to give a chance"
        else "${pct(confidence)} chance what comes next looks like ${name(token)}, from $samples comparable times"

    /** "47 judged · Brier 0.21 vs 0.24 for its hit rate: a little better than guessing the usual" */
    fun calibration(c: PredictionLedger.Calibration): String {
        if (c.n < WARM) return "${c.n} judged with their chance: too few to score yet"
        val verdict =
            when {
                c.skill >= 0.10 -> "its chances have been honest and useful"
                c.skill > 0.0 -> "a little better than always saying its usual"
                else -> "no better than always saying its usual: trust its chances less"
            }
        return "${c.n} judged · Brier %.2f vs %.2f for its hit rate: $verdict".format(c.brier, c.baseline)
    }
}
