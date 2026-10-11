package com.jarvis.app.brain

import com.jarvis.app.data.local.ErrandRow
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Things to do at a place or within a window (2026-09-28: "location based tasks and tasks to
 * be completed during a certain period of time"). "When in town: buy bread" comes up when he
 * is in town. "Renew the ID this week" sits on the list all week and speaks as the week runs
 * out. Deterministic: the words he types, the place the phone reads, and the clock.
 */
object Errands {
    data class Parsed(val title: String, val place: String?, val windowStart: Long?, val windowEnd: Long?)

    /** After he says "not now", this long before it comes up again at a place. */
    const val PLACE_QUIET_MS = 2 * 60 * 60_000L

    /** "When I leave" fires within this long of the place changing. */
    const val LEFT_WITHIN_MS = 30 * 60_000L

    /** A window closing within this long is said once. */
    const val CLOSING_MS = 3 * 60 * 60_000L

    /** The place categories he can name, besides his own spots. */
    val CATEGORIES = com.jarvis.app.brain.World.PICKABLE.toSet()

    /** An errand that waits for him to leave a place is filed under this prefix ("LEAVE:HOME"). */
    const val LEAVE = "LEAVE:"

    /** What people call a place, as the place it is ("the house" is home, "the shop" the market). */
    private val SAYS =
        mapOf(
            "house" to "HOME", "home" to "HOME", "hostel" to "HOSTEL", "room" to "HOSTEL",
            "market" to "MARKET", "supermarket" to "MARKET", "shop" to "MARKET", "shops" to "MARKET", "naivas" to "MARKET",
            "town" to "TOWN", "church" to "CHURCH", "campus" to "CAMPUS", "school" to "CAMPUS", "uni" to "CAMPUS", "university" to "CAMPUS",
            "library" to "LIBRARY", "gym" to "GYM", "class" to "LECTURE_HALL",
            "hospital" to "HOSPITAL", "clinic" to "HOSPITAL", "stage" to "STAGE", "pitch" to "FIELD",
        )
    private val GOING = Regex("""^(?:remind me to\s+|remind me\s+)?(.+?)\s+(?:when|once|next time)\s+(?:i|i'm|im)\s+(?:go|get|reach|arrive|am)\s+(?:to|at|in)?\s*(?:the\s+)?(\w+)\s*$""", RegexOption.IGNORE_CASE)
    private val GOING_LEAD = Regex("""^(?:remind me\s+)?(?:when|once|next time)\s+(?:i|i'm|im)\s+(?:go|get|reach|arrive|am)\s+(?:to|at|in)?\s*(?:the\s+)?(\w+)\s*[:,\-–]?\s+(?:remind me to\s+)?(.+)$""", RegexOption.IGNORE_CASE)
    private val LEAVING = Regex("""^(?:remind me to\s+|remind me\s+)?(.+?)\s+(?:when|once|before|as)\s+(?:i|i'm|im)\s+(?:leave|leaving|go out of|step out of|get out of)\s*(?:the\s+)?(\w+)?\s*$""", RegexOption.IGNORE_CASE)
    private val LEAVING_LEAD = Regex("""^(?:remind me\s+)?(?:when|once|before|as)\s+(?:i|i'm|im)\s+(?:leave|leaving)\s*(?:the\s+)?(\w+)?\s*[:,\-–]?\s+(?:remind me to\s+)?(.+)$""", RegexOption.IGNORE_CASE)

    private val WEEKDAYS = DayOfWeek.entries.associateBy { it.name.lowercase(Locale.ROOT) } + DayOfWeek.entries.associateBy { it.name.lowercase(Locale.ROOT).take(3) }

    /**
     * An errand in [text], or null when it is an ordinary task or reminder (no place and no
     * window). [places] are the places he can be at: the categories and his own named ones.
     */
    fun parse(text: String, now: ZonedDateTime, places: Set<String> = CATEGORIES): Parsed? {
        val line = text.trim().replace(Regex("""\s+"""), " ")
        if (line.isEmpty()) return null
        // "… when I go to the market", "… when I leave the house" (repair notes K, 2026-10-07).
        fun said(word: String?): String? = word?.lowercase(Locale.ROOT)?.let { w -> SAYS[w] ?: places.firstOrNull { it.equals(w, ignoreCase = true) } }
        LEAVING.find(line)?.let { m -> return Parsed(clean(m.groupValues[1]), LEAVE + (said(m.groupValues[2].ifBlank { "home" }) ?: "HOME"), null, null) }
        LEAVING_LEAD.find(line)?.let { m -> return Parsed(clean(m.groupValues[2]), LEAVE + (said(m.groupValues[1].ifBlank { "home" }) ?: "HOME"), null, null) }
        GOING.find(line)?.let { m -> said(m.groupValues[2])?.let { place -> return Parsed(clean(m.groupValues[1]), place, null, null) } }
        GOING_LEAD.find(line)?.let { m -> said(m.groupValues[1])?.let { place -> return Parsed(clean(m.groupValues[2]), place, null, null) } }
        val known = (places + CATEGORIES).associateBy { it.lowercase(Locale.ROOT).replace('_', ' ') }
        val placeWords = known.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        var title = line
        var place: String? = null
        // "when in town: buy bread", "at the library - return books", "buy bread when in town", "buy bread in town".
        val lead = Regex("""^(?:(?:when|once|if|next time)\s+(?:i'?m\s+|i am\s+)?)?(?:at|in)\s+(?:the\s+)?($placeWords)\b\s*[:,\-–]\s*(.+)$""", RegexOption.IGNORE_CASE).find(line)
        val tail = Regex("""^(.+?)\s+(?:(?:when|once|if|next time)\s+(?:i'?m\s+|i am\s+)?)?(?:at|in)\s+(?:the\s+)?($placeWords)$""", RegexOption.IGNORE_CASE).find(line)
        when {
            lead != null -> { place = known[lead.groupValues[1].lowercase(Locale.ROOT)]; title = lead.groupValues[2] }
            tail != null -> { place = known[tail.groupValues[2].lowercase(Locale.ROOT)]; title = tail.groupValues[1] }
        }
        val (window, rest) = window(title, now)
        if (place == null && window == null) return null
        title = rest.trim().trimEnd('.', ',').replaceFirstChar { it.uppercase() }
        if (title.isBlank()) return null
        return Parsed(title.take(80), place, window?.first?.toInstant()?.toEpochMilli(), window?.second?.toInstant()?.toEpochMilli())
    }

    /** The window a line names ("this week", "by Friday", "between 2 and 4pm", "this weekend") and the line without it. */
    private fun window(line: String, now: ZonedDateTime): Pair<Pair<ZonedDateTime, ZonedDateTime>?, String> {
        val low = line.lowercase(Locale.ROOT)
        fun endOf(d: LocalDate) = d.atTime(23, 59).atZone(now.zone)
        fun startOf(d: LocalDate) = d.atStartOfDay(now.zone)
        val today = now.toLocalDate()
        fun cut(m: MatchResult) = (line.substring(0, m.range.first) + line.substring(m.range.last + 1)).replace(Regex("""\s+"""), " ").trim()

        Regex("""\b(?:this|by the end of the|before the end of the|end of the)\s+week\b""").find(low)?.let {
            return (now to endOf(today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)))) to cut(it)
        }
        Regex("""\b(?:this|on the|over the)\s+weekend\b""").find(low)?.let {
            val sat = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
            return (maxOf(now, startOf(sat)) to endOf(sat.plusDays(1))) to cut(it)
        }
        Regex("""\b(by|before|until)\s+(?:the\s+)?(today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|mon|tue|wed|thu|fri|sat|sun)\b""").find(low)?.let { m ->
            val day =
                when (val w = m.groupValues[2]) {
                    "today" -> today
                    "tomorrow" -> today.plusDays(1)
                    else -> today.with(TemporalAdjusters.nextOrSame(WEEKDAYS.getValue(w)))
                }
            val end = if (m.groupValues[1] == "before") startOf(day) else endOf(day)
            if (end.isAfter(now)) return (now to end) to cut(m)
        }
        Regex("""\b(?:between|from)\s+(\d{1,2}(?::\d{2})?\s*(?:am|pm)?)\s+(?:and|to|-)\s+(\d{1,2}(?::\d{2})?\s*(?:am|pm)?)(\s+(?:today|tomorrow))?""").find(low)?.let { m ->
            val span = com.jarvis.app.sensors.RoutineForm.span("${m.groupValues[1]}-${m.groupValues[2]}") ?: return@let
            var day = if (m.groupValues[3].trim() == "tomorrow") today.plusDays(1) else today
            if (m.groupValues[3].isBlank() && day.atTime(span.second).atZone(now.zone).isBefore(now)) day = day.plusDays(1)
            return (day.atTime(span.first).atZone(now.zone) to day.atTime(span.second).atZone(now.zone)) to cut(m)
        }
        return null to line
    }

    private fun clean(t: String) = t.trim().trimEnd('.', ',').removePrefix("to ").replaceFirstChar { it.uppercase() }.take(80)

    /** Is he where [errand] can be done? A campus errand can be done anywhere on campus; the library's only in it. */
    fun at(errand: ErrandRow, place: String?): Boolean {
        val want = errand.place ?: return false
        val here = place ?: return false
        return want.equals(here, ignoreCase = true) || (PlaceAreas.area(want) == want.uppercase(Locale.ROOT) && PlaceAreas.area(here) == want.uppercase(Locale.ROOT))
    }

    /** What to say now, and why: an errand for where he just is, or one whose window is closing. */
    fun due(
        open: List<ErrandRow>,
        place: String?,
        nowMs: Long,
        /** Where he was before [place], and when he moved: for "when I leave" and "once on arrival". */
        previous: String? = null,
        changedAt: Long? = null,
    ): List<Pair<ErrandRow, String>> =
        open.mapNotNull { e ->
            if (e.doneAt != null) return@mapNotNull null
            if (e.windowStart != null && nowMs < e.windowStart) return@mapNotNull null
            // Once per arrival, not every two hours he stays (repair notes M3): said since he got here, it waits.
            val quiet = e.nudgedAt?.let { n -> if (changedAt != null) n >= changedAt else nowMs - n < PLACE_QUIET_MS } == true
            val leave = e.place?.takeIf { it.startsWith(LEAVE) }?.removePrefix(LEAVE)
            when {
                // "When I leave the house": the moment the place changes from it, once.
                leave != null ->
                    if (previous != null && changedAt != null && nowMs - changedAt <= LEFT_WITHIN_MS && (PlaceCapabilities.samePlace(previous, leave) || PlaceAreas.area(previous) == leave) &&
                        !PlaceCapabilities.samePlace(place, leave) && (e.nudgedAt == null || e.nudgedAt < changedAt)
                    ) e to "you've just left ${leave.lowercase(Locale.ROOT).replace('_', ' ')}" else null
                at(e, place) && !quiet && (e.windowEnd == null || nowMs <= e.windowEnd) -> e to "you're at ${place!!.lowercase(Locale.ROOT).replace('_', ' ')}"
                e.windowEnd != null && e.windowEnd - nowMs in 0..CLOSING_MS && (e.nudgedAt == null || e.nudgedAt < e.windowEnd - CLOSING_MS) ->
                    e to "its window closes at ${java.time.Instant.ofEpochMilli(e.windowEnd).atZone(java.time.ZoneId.systemDefault()).toLocalTime().let { "%02d:%02d".format(it.hour, it.minute) }}"
                else -> null
            }
        }

    /** On today's list: its window is open today, or it waits for a place (shown with where). */
    fun onToday(open: List<ErrandRow>, now: ZonedDateTime): List<ErrandRow> {
        val endOfDay = now.toLocalDate().atTime(LocalTime.MAX).atZone(now.zone).toInstant().toEpochMilli()
        val nowMs = now.toInstant().toEpochMilli()
        return open.filter { e -> e.doneAt == null && (e.windowStart == null || e.windowStart <= endOfDay) && (e.windowEnd == null || e.windowEnd >= nowMs - 24 * 60 * 60_000L) }
    }

    /** "@ town · by Sun", "closes 16:00", "missed its window" — the row's line under the title. */
    fun meta(e: ErrandRow, now: ZonedDateTime): String {
        val nowMs = now.toInstant().toEpochMilli()
        val parts = mutableListOf<String>()
        e.place?.let { p -> parts += if (p.startsWith(LEAVE)) "when you leave " + p.removePrefix(LEAVE).lowercase(Locale.ROOT) else "@ " + p.lowercase(Locale.ROOT).replace('_', ' ') }
        e.windowEnd?.let { end ->
            val at = java.time.Instant.ofEpochMilli(end).atZone(now.zone)
            parts +=
                when {
                    end < nowMs -> "window passed"
                    at.toLocalDate() == now.toLocalDate() -> "by %02d:%02d".format(at.hour, at.minute)
                    else -> "by " + at.dayOfWeek.name.take(3).lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
                }
        }
        return parts.joinToString(" · ")
    }
}
