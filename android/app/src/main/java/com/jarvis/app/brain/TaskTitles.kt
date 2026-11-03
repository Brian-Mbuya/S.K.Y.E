package com.jarvis.app.brain

/**
 * A task's name is words, never message junk (2026-11-03, Brian: "Edit video for publicity — +254 743 125012" on HOME, TODAY
 * and BODY). The model names the task ([com.jarvis.app.ai.MessageMind.deed]); this guard, in code, takes out what no name
 * should hold: phone numbers, links, and the dash left behind them.
 */
object TaskTitles {
    private val PHONE = Regex("""\+?\d[\d\s()-]{7,}\d""")
    private val LINK = Regex("""(?i)\b(?:https?://|www\.)\S+|\b\S+\.(?:com|ke|org|net|io|ly)/\S*""")

    fun clean(title: String): String =
        title.replace(LINK, " ").replace(PHONE, " ")
            .replace(Regex("""\s+"""), " ").trim()
            .trimEnd('—', '-', '·', ':', ',', ' ')
            .ifBlank { title.trim() }

    private val SENDER_NUMBER = Regex("""\s+[—-]\s+\+?\d[\d\s()-]{7,}\d\s*$""")

    /** For any task shown: only the "— +254 743 125012" a message's sender left on its end (one he typed keeps its digits). */
    fun shown(title: String): String = title.replace(SENDER_NUMBER, "").trim()
}
