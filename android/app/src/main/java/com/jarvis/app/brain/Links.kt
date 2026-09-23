package com.jarvis.app.brain

/**
 * A meeting link riding in a reminder's words (2026-09-23). The Dell keeps
 * only a reminder's text, so an online class's Meet link travels inside it:
 * the alarm offers Join, the screen and the watch show the words without it.
 * Pure Kotlin.
 */
object Links {
    private val ANY = Regex("""https?://\S+""")
    private val TRAILING = Regex("""\s*·?\s*https?://\S+""")

    /** The first link in any of [texts], or null. */
    fun find(vararg texts: String?): String? =
        texts.filterNotNull().firstNotNullOfOrNull { ANY.find(it)?.value?.trimEnd('.', ',', ')') }

    /** The words without the link. */
    fun strip(title: String): String = title.replace(TRAILING, "").trim().ifBlank { title }
}
