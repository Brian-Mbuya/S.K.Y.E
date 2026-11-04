package com.jarvis.app.brain

/**
 * The best thing to watch right now (2026-11-04, Brian: "when it reaches a notice and questions, i.e mood, motivation,
 * lonely, depressed, okay, happy and uses the criteria to pick the best one for the moment"). Arithmetic over the week's
 * slate, on the phone, in no time and with the Dell off: the P4 already said what each story is, and his taste came with
 * the slate. A mood he states outranks every pattern; a low mood leads with warmth rather than assuming he wants a film
 * about suffering, and "Wreck me" is there for when he does.
 */
object FilmPick {
    enum class Mood(val said: String, val weights: Map<String, Double>, val heavy: Double = 0.0) {
        MOTIVATED("Motivated", mapOf("mastery" to 1.5, "uplifting" to 1.0, "mind_game" to 0.3)),
        LONELY("Lonely", mapOf("friendship" to 1.2, "romance" to 1.0, "comfort" to 0.8, "funny" to 0.6, "devastating" to -0.5, "villain_wins" to -0.8), heavy = -0.3),
        DEPRESSED("Depressed", mapOf("comfort" to 1.2, "funny" to 1.0, "uplifting" to 1.0, "friendship" to 0.6, "devastating" to -1.2, "villain_wins" to -1.5), heavy = -1.0),
        OKAY("Okay", mapOf("twist" to 0.4, "mind_game" to 0.4)),
        HAPPY("Happy", mapOf("funny" to 0.8, "romance" to 0.6, "twist" to 0.5, "mind_game" to 0.5, "wit_charm" to 0.5)),
        WRECK_ME("Wreck me", mapOf("devastating" to 2.0, "villain_wins" to 1.0, "romance" to 0.4, "comfort" to -1.0), heavy = 0.5),
        ;

        companion object {
            fun of(said: String): Mood? = entries.firstOrNull { it.said == said }
        }
    }

    data class Title(
        val imdbId: String,
        val kind: String,
        val title: String,
        val year: Int?,
        val runtimeMin: Int?,
        val rating: Double,
        val traits: Map<String, Int>,
        val tone: String,
        val pitch: String,
        val onList: Boolean = false,
        val surprise: Boolean = false,
    ) {
        val series: Boolean get() = kind == "series"
        val top: String? get() = traits.maxByOrNull { it.value }?.key
    }

    /** The moment: how long he has, what his body and his week say. */
    data class Moment(
        val mood: Mood,
        val minutes: Int,
        /** A short night, or he said he is unwell. */
        val tired: Boolean = false,
        /** Something due within two days. */
        val deadlineSoon: Boolean = false,
        /** What he watched last, so one kind of story does not repeat. */
        val lastTop: String? = null,
    )

    data class Pick(val title: Title, val score: Double, val why: String, val fits: String)

    /** A title the time left cannot hold is not offered: an unknown length counts as two hours. */
    fun fits(t: Title, minutes: Int): Boolean = if (t.series) (t.runtimeMin ?: 45) <= minutes else (t.runtimeMin ?: 120) <= minutes

    private fun length(m: Int) = if (m >= 60) "${m / 60}h ${"%02d".format(m % 60)}" else "${m}m"

    /** "1h 53", "3 episodes in your 2h 30", for the line under a title. */
    fun fitsLine(t: Title, minutes: Int): String {
        val run = t.runtimeMin
        return when {
            !t.series -> run?.let { length(it) } ?: "length unknown"
            run == null || run <= 0 -> "series"
            else -> "${minutes / run} episodes in your ${length(minutes)}"
        }
    }

    private val WORDS =
        mapOf(
            "romance" to "a love story",
            "funny" to "funny",
            "uplifting" to "leaves you fired up",
            "devastating" to "it will hurt",
            "twist" to "a big twist",
            "villain_wins" to "no easy ending",
            "mastery" to "someone rising on skill",
            "mind_game" to "keeps your mind busy",
            "wit_charm" to "a sharp, charming lead",
            "friendship" to "real bonds",
            "meaning" to "asks what it's all for",
            "comfort" to "warm and easy",
        )

    fun score(t: Title, taste: Map<String, Double>, m: Moment): Double {
        fun weigh(weights: Map<String, Double>) = t.traits.entries.sumOf { (k, v) -> (weights[k] ?: 0.0) * v / 3.0 }
        var s = weigh(taste) + 1.5 * weigh(m.mood.weights) + (t.rating - 7.5) * 0.3
        if ("romance" in t.traits && "funny" in t.traits) s += 0.4
        if (t.onList) s += 0.3
        if (t.tone == "heavy") s += m.mood.heavy
        if (m.tired) {
            s += 0.6 * ((t.traits["comfort"] ?: 0) / 3.0)
            if (t.tone == "heavy") s -= 0.6
            s -= 0.3 * ((t.traits["mind_game"] ?: 0) / 3.0)
        }
        if (m.deadlineSoon && t.tone == "heavy") s -= 0.4
        if (m.lastTop != null && t.top == m.lastTop) s -= 0.3
        return s
    }

    /** The [n] best for this moment, each a different kind of story when it can be, each with why, in words. */
    fun pick(titles: List<Title>, taste: Map<String, Double>, moment: Moment, n: Int = 3): List<Pick> {
        val fair = titles.filter { fits(it, moment.minutes) }.sortedByDescending { score(it, taste, moment) }
        val out = mutableListOf<Title>()
        for (t in fair) if (out.size < n && out.none { it.top == t.top }) out += t
        for (t in fair) if (out.size < n && t !in out) out += t
        return out.map { Pick(it, score(it, taste, moment), why(it), fitsLine(it, moment.minutes)) }
    }

    private fun why(t: Title): String {
        val kinds = t.traits.entries.sortedByDescending { it.value }.mapNotNull { WORDS[it.key] }.take(2).joinToString(", ")
        val own = if (t.onList) "on your list" else if (t.surprise) "one you'd not have picked" else null
        return listOfNotNull(kinds.ifBlank { null }, own).joinToString(" · ")
    }
}
