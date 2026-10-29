package com.jarvis.app.ai

import com.jarvis.app.capture.Capture
import com.jarvis.app.capture.CaptureKind

/**
 * Which words go to the on-phone brain and which stay with the rules (2026-10-07). The rules
 * keep what they already do well and instantly: commands, a reminder with a time, a deadline
 * with a unit and a date. A question, or a request the parser cannot pin down, goes to the
 * brain. "Remember …" is kept without the model at all.
 */
object Ask {
    private val QUESTION_START =
        Regex(
            """^(what|what's|whats|when|where|who|whom|whose|why|how|which|should|shall|can|could|would|will|do|does|did|is|are|am|was|were|have|has|tell me|explain|help|summari[sz]e|plan|optimi[sz]e|organi[sz]e|suggest|give me|show me|catch me up|any|jarvis|hey jarvis|ok jarvis|skye|hey skye|ok skye|nisaidie|ni nini|niko na)\b""",
            RegexOption.IGNORE_CASE,
        )
    private val WHY_START = Regex("""^(why|how come)\b""", RegexOption.IGNORE_CASE)
    /** "Am I free tomorrow at 2", "do I have class at 10": asking about a time, never setting one (2026-10-12). */
    private val YES_NO = Regex("""^(am i|are we|is there|is it|is my|do i|did i|have i|will i|can i make|should i)\b""", RegexOption.IGNORE_CASE)
    private val REMEMBER =Regex("""^(?:(?:jarvis|skye)[, ]+)?(?:please\s+)?remember(?:\s+that)?\s+(.{3,200})$""", RegexOption.IGNORE_CASE)

    /** "remember that I don't gym on Fridays" → "I don't gym on Fridays"; null for anything else. */
    fun remember(text: String): String? = REMEMBER.find(text.trim())?.groupValues?.get(1)?.trim()?.removeSuffix(".")

    /** Whether [text] is for the brain rather than the capture parser. */
    fun isForBrain(text: String, capture: Capture?): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        // "why wake me at 5:45" is a question about a time, never a new alarm.
        if (WHY_START.containsMatchIn(t) || YES_NO.containsMatchIn(t)) return true
        // What the parser pins down exactly stays with it: no model between him and his alarm.
        if (capture != null) {
            if (capture.kind == CaptureKind.REMINDER && capture.time != null && !t.endsWith("?")) return false
            if (capture.kind == CaptureKind.DEADLINE && capture.unitCode != null && capture.date != null && !t.endsWith("?")) return false
            if (capture.kind == CaptureKind.REMOVE) return false
        }
        return t.endsWith("?") || QUESTION_START.containsMatchIn(t)
    }
}
