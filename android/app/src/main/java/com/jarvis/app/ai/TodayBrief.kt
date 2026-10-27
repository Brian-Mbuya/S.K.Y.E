package com.jarvis.app.ai

import android.content.Context
import com.jarvis.app.brain.JarvisContext

/**
 * Today's brief, whenever he asks for it (2026-10-27, Brian: "today's brief should be somewhere accessible so i can check it
 * at any time of the day"). HOME pops it in the morning until "Got it"; this is the same words at any hour: on TODAY under
 * the day, and from the bar ("brief", "today's brief"). The P4's words when it wrote them, Gemma's when it did, the
 * phone's own lines when neither could; the night, the weather and the time said by the code around them.
 */
object TodayBrief {
    data class Brief(val title: String, val text: String, val by: String)

    /** "brief", "today's brief", "morning brief", "my brief", "read me the brief". */
    val ASK = Regex("""^\s*(?:(?:show|read|open|give)(?:\s+me)?\s+)?(?:(?:today'?s|todays|the|my|this\s+morning'?s|morning)\s+)*brief(?:ing)?\s*(?:for\s+today)?\s*[?.!]*\s*$""", RegexOption.IGNORE_CASE)

    fun morning(context: Context, ctx: JarvisContext): Brief {
        val day = ctx.now.toLocalDate()
        val facts = com.jarvis.app.brain.Briefing.morningBody(ctx)
        val by = BriefWriter.by(context, day, facts)
        val body = BriefWriter.written(context, day, facts) ?: facts
        val text = com.jarvis.app.brain.Briefing.assemble(ctx, body).removePrefix(com.jarvis.app.brain.Briefing.opening(ctx)).trim()
        return Brief("Today's brief", text, by ?: "skye")
    }

    /** Who wrote it, said short. */
    fun byLine(by: String): String =
        when (by) {
            "p4" -> "written by the P4"
            "gemma" -> "written by Gemma"
            else -> "Skye's own lines"
        }
}
