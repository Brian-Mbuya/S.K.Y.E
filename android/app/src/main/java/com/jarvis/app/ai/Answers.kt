package com.jarvis.app.ai

import com.jarvis.app.ai.Briefing.Topic

/**
 * The questions Jarvis can answer exactly, at once, with no model (2026-10-07): when he
 * asks about his next class, his money, today, tomorrow, his tasks or his deadlines, the
 * deterministic brain already holds the answer, and a small model can only get it wrong
 * slower (on his phone it said "64% battery, not over budget" to a man KSh 992 over).
 * The model gets what is left — and even then, only the sections the question is about.
 */
object Answers {
    private val TOPICS: List<Pair<Topic, Regex>> =
        listOf(
            Topic.NEXT to Regex("""\b(next class|next lecture|leave|leaving|class|lecture|what'?s next|where am i going|venue|room)\b"""),
            Topic.MONEY to Regex("""\b(money|budget|spent|spend|spending|balance|broke|m-?pesa|fuliza|cash|afford|ksh|shillings?)\b"""),
            Topic.TOMORROW to Regex("""\b(tomorrow|kesho)\b"""),
            Topic.TODAY to Regex("""\b(today|tonight|this evening|this afternoon|this morning|plan|schedule|agenda|what'?s on|free|busy|leo)\b"""),
            Topic.TASKS to Regex("""\b(tasks?|to ?do|todo|errands?)\b"""),
            Topic.DEADLINES to Regex("""\b(deadlines?|due|cats?|assignments?|exams?|coursework|project|submit|submission|revise|revision|study|studying|read)\b"""),
            Topic.BODY to Regex("""\b(sleep|slept|steps|walked|heart|workout|gym|wake|bed ?time|tired)\b"""),
            Topic.NOTES to Regex("""\b(remember|know about me|my notes|you know)\b"""),
            Topic.LEARNED to Regex("""\b(usually|habit|pattern|learn(ed|t)?|predict|likely|normally)\b"""),
            Topic.CALENDAR to Regex("""\b(calendar|event|meeting|meet)\b"""),
            Topic.NOW to Regex("""\b(battery|charge|where am i|status)\b"""),
        )

    /** Words that ask Jarvis to *do* or *reason*, not to read back: those go to the model. */
    private val REASON =
        Regex("""\b(why|should|could|would|can you|help|advise|advice|suggest|recommend|explain|how do|how can|how to|best|better|plan my|remind|add|set|tick|mark|search|look up|find|who is|who was|what is a|what are|define|tell me about|compare|write|draft)\b""")

    /** The sections [question] is about; empty when it names none. */
    fun topics(question: String): Set<Topic> {
        val q = question.lowercase()
        return TOPICS.filter { (_, re) -> re.containsMatchIn(q) }.map { it.first }.toSet()
    }

    /**
     * The exact answer from [sections] when [question] only asks to read back what Jarvis
     * knows about one or two topics; null when it needs reasoning, an act, or the world.
     */
    fun direct(question: String, sections: Map<Topic, String>): String? {
        val q = question.lowercase()
        if (REASON.containsMatchIn(q)) return null
        val wanted = topics(question).filter { it != Topic.LEARNED }
        if (wanted.isEmpty() || wanted.size > 2) return null
        // "what's on tomorrow" is about tomorrow, not today, even though it says "what's on".
        val chosen = if (Topic.TOMORROW in wanted) listOf(Topic.TOMORROW) else wanted
        val parts = chosen.map { t -> sections[t] ?: empty(t) }
        return parts.joinToString("\n\n").trim().takeIf { it.isNotEmpty() }
    }

    private fun empty(t: Topic): String =
        when (t) {
            Topic.NEXT -> "No more classes on the timetable today."
            Topic.TASKS -> "No open tasks."
            Topic.DEADLINES -> "No deadlines in the next three weeks."
            Topic.MONEY -> "I haven't read any M-Pesa messages yet, so I don't know your money."
            Topic.BODY -> "I have no sleep or step readings yet."
            Topic.NOTES -> "You haven't asked me to remember anything yet."
            Topic.CALENDAR -> "Nothing on your calendar in the next three days."
            else -> "Nothing to say about that yet."
        }
}
