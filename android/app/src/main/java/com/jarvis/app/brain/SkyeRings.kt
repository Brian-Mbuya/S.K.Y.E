package com.jarvis.app.brain

import java.util.Locale

/**
 * The rings Skye arms for her plan, kept to one per planned slot (2026-11-17).
 *
 * Brian's day on build 686 showed "Work on COSC 482 — open the computer system project 1 (posted in Saif's group 4t"
 * four times, at 16:45, 22:00 and 00:30, and COSC 428's assignment three times. Each was a ring left behind: Skye arms a
 * phone reminder for a planned task and remembers it by its row id; once the Dell's copy of that reminder comes back, the
 * phone's row gives way to it (one alarm, never two), so the id she remembered is gone. Her own ring then looked like
 * something else in his day, the task's slot clashed with it and was moved, and the old ring, which she could no longer
 * find, stayed. Every sync left one more.
 *
 * So a ring is known by what it is, not by its row: Skye's wording at a planned slot's minute. Pure, so it is tested.
 */
object SkyeRings {
    /** How Skye names the work for a piece of coursework; he never types this. */
    const val WORK_ON = "Work on "

    /** A ring this close to a slot's start is that slot's ring. */
    const val SAME_MINUTE_MS = 60_000L

    /** Longest title a row or a ring gets: one line on HOME. */
    const val SHORT = 48

    data class Ring(val id: String, val title: String, val at: Long)

    data class Slot(val start: Long, val title: String?)

    /**
     * A chat's line made short enough to be a row: "COSC 482 — open the computer system project 1 (posted in Saif's
     * group 4th year project🠩" is "COSC 482 — open the computer system project 1". Where it was posted goes, symbols and
     * emoji go, and a long one is cut at a word.
     */
    fun short(title: String, max: Int = SHORT): String {
        var t = title.replace(Regex("""\s*\((?:posted|sent|shared|from)\b[^)]*\)?""", RegexOption.IGNORE_CASE), "")
        t = buildString {
            var i = 0
            while (i < t.length) {
                val cp = t.codePointAt(i)
                if (Character.isLetterOrDigit(cp) || Character.isSpaceChar(cp) || cp.toChar() in KEEP) appendCodePoint(cp) else append(' ')
                i += Character.charCount(cp)
            }
        }
        t = t.replace(Regex("""\s+"""), " ").trim().trimEnd('—', '–', '-', ':', ',', '.', ' ')
        if (t.length <= max) return t
        val cut = t.take(max + 1).substringBeforeLast(' ').trimEnd('—', '–', '-', ':', ',', ' ')
        return if (cut.length >= max / 2) cut else t.take(max).trimEnd()
    }

    private const val KEEP = "—–-:,.&/'+#@"

    /** The title of the work Skye places for a piece of coursework. */
    fun work(courseworkTitle: String): String = WORK_ON + short(courseworkTitle)

    private fun key(title: String): String = title.lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ").trim().take(60)

    /** The words and minute of a ring Skye armed, as she writes it down: "1763390700000|work on cosc 428 — assignment". */
    fun made(title: String, at: Long): String = "${at / SAME_MINUTE_MS}|${key(title)}"

    /** Skye's own ring: one she wrote down when she armed it, or her coursework wording (rings armed before 687). */
    fun isSkyes(r: Ring, made: Set<String>, titles: Set<String> = emptySet()): Boolean =
        (r.title.startsWith(WORK_ON) && Things.unitOf(r.title) != null) ||
            key(r.title) in titles ||
            listOf(0L, -SAME_MINUTE_MS / 2, SAME_MINUTE_MS / 2).any { made(r.title, r.at + it) in made }

    /** The slot [r] rings for, if any: one at its minute, with its words when the slot says what it is. */
    private fun slotOf(r: Ring, slots: List<Slot>): Slot? =
        slots.filter { kotlin.math.abs(it.start - r.at) < SAME_MINUTE_MS }.firstOrNull { it.title == null || key(it.title) == key(r.title) }

    /**
     * Skye's rings that ring for nothing: not at a slot she planned, or a second ring for one slot. These are taken off
     * the phone (and the Dell). His own reminders are never in here.
     */
    fun orphans(
        rings: List<Ring>,
        slots: List<Slot>,
        made: Set<String>,
        /** Titles of tasks she pinned today: a ring with one of these words is hers (rings armed before 691 were not written down). */
        titles: Set<String> = emptySet(),
    ): List<Ring> {
        val kept = mutableSetOf<Slot>()
        val mine = titles.map { key(it) }.toSet()
        return rings.filter { isSkyes(it, made, mine) }.sortedWith(compareBy<Ring> { !it.id.startsWith("local:") }.thenBy { it.id }).filter { r ->
            val s = slotOf(r, slots)
            if (s == null || s in kept) true else { kept += s; false }
        }
    }

    /** The ring already armed for a slot, so a slot is never armed twice. */
    fun ringFor(rings: List<Ring>, slot: Slot): Ring? = rings.firstOrNull { kotlin.math.abs(it.at - slot.start) < SAME_MINUTE_MS && (slot.title == null || key(it.title) == key(slot.title)) }

    /** He means the gym: "going to the gym", "gym now", "workout at 5". */
    private val GYM = Regex("""(?i)\b(gym|workout|work out|training)\b""")

    fun gym(title: String): Boolean = GYM.containsMatchIn(title)
}
