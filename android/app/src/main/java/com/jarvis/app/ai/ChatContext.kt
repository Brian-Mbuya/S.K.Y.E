package com.jarvis.app.ai

import com.jarvis.app.brain.Announced
import com.jarvis.app.brain.MessageReader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the phone's model sees around a line (2026-11-03, Brian: "add a way for the ai to gain more context on whats
 * happening to generate better names and to know what exactly are tasks and which one arent"). One line read alone made
 * "Jose turn off pls", "Ebu check n send" and "Paste number alafu uwashe" tasks: the chat around each said they were asks
 * settled there and then, or meant for someone else.
 *
 * A pack holds the chat (its name, and what kind of chat it is), the last lines in it with their times and who said them,
 * his units, today's classes and open tasks, and what he decided about lines like it before. [render] keeps it inside
 * the model's budget, dropping the oldest lines first. Facts only: the model decides, the pack never does.
 */
object ChatContext {
    /** Lines of the chat shown at most; older ones are trimmed first. */
    const val LINES = 8

    /** The pack's budget in characters (~350 tokens), so the prompt stays well inside Gemma's window on the phone. */
    const val BUDGET = 1_400

    data class Line(val at: Long, val who: String, val text: String, val mine: Boolean = false)

    data class Pack(
        val chat: String,
        val kind: String,
        val lines: List<Line>,
        val units: List<String> = emptyList(),
        val classesToday: List<String> = emptyList(),
        val openTasks: List<String> = emptyList(),
        /** What the chat's club or group is, looked up on the web by its name ([TermBook]). */
        val about: String? = null,
        /** "'paste it' → not a task": his own verdicts on lines like this one. */
        val decided: List<String> = emptyList(),
    )

    private val CLUB = Regex("""(?i)\b(fellowship|church|choir|club|rotaract|aiesec|gdg|society|community|ministry|cu\b|team)\b""")
    private val UNIT_CHAT = Regex("""(?i)\b[a-z]{3,4}\s?\d{3}\b""")

    /** What kind of chat [title] is, said plainly for the model. */
    fun kindOf(title: String, group: Boolean): String =
        when {
            Announced.isClassGroup(title) -> "his class group, where classes are announced"
            !group -> "a one-to-one chat with ${title.take(30)}"
            UNIT_CHAT.containsMatchIn(title) -> "a unit's study group"
            CLUB.containsMatchIn(title) -> "a club or fellowship group"
            else -> "a group chat"
        }

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

    /**
     * The pack as prompt text, at most [budget] characters: the chat, what he has today, his past verdicts, then the
     * newest lines that fit (the oldest go first).
     */
    fun render(p: Pack, zone: ZoneId, budget: Int = BUDGET): String {
        val head =
            buildString {
                appendLine("Chat: ${p.chat.take(40)} (${p.kind}).")
                p.about?.let { appendLine("About it: ${it.take(200)}") }
                if (p.units.isNotEmpty()) appendLine("Brian's units: ${p.units.take(8).joinToString(", ")}.")
                if (p.classesToday.isNotEmpty()) appendLine("His classes today: ${p.classesToday.take(4).joinToString(", ")}.")
                if (p.openTasks.isNotEmpty()) appendLine("His open tasks: ${p.openTasks.take(4).joinToString("; ") { it.take(50) }}.")
                if (p.decided.isNotEmpty()) appendLine("He decided before: ${p.decided.take(3).joinToString("; ") { it.take(70) }}.")
            }
        fun said(l: Line) = "${Instant.ofEpochMilli(l.at).atZone(zone).format(CLOCK)} ${if (l.mine) "Brian" else l.who.take(20)}: ${l.text.replace('\n', ' ').take(140)}"
        val room = budget - head.length - 30
        val kept = ArrayDeque<String>()
        var used = 0
        for (l in p.lines.takeLast(LINES).asReversed()) {
            val s = said(l)
            if (used + s.length + 1 > room) break
            kept.addFirst(s)
            used += s.length + 1
        }
        return head + (if (kept.isEmpty()) "" else "Earlier in this chat:\n" + kept.joinToString("\n") + "\n")
    }

    /** Who said [m], as the model should name them: his own name for his lines, else the sender, else the chat. */
    fun who(sender: String?, chat: String): String = sender?.trim()?.takeIf { it.isNotBlank() } ?: MessageReader.shortName(chat).ifBlank { chat }

    /** A phone number shown as a name ("+254 743 125012") is no name for a task. */
    fun isNumber(name: String): Boolean = Regex("""^[+\d][\d\s()-]{6,}$""").matches(name.trim())
}
