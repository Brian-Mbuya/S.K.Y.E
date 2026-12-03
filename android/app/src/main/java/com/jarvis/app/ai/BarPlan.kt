package com.jarvis.app.ai

import android.util.Log
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.SamplerConfig
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The bar, read by the phone's Gemma (2026-10-28, Brian: "make the input bar the gemma model … i tried putting two alarms
 * for tomorrow … is there even reasoning here?"). Until now the model gave one word for a few lines; the rules did the
 * rest, so "put two alarms for morning, at 7:30 and at 8am" became one reminder named after the whole sentence.
 *
 * Now the model reads what the line asks for into a closed list of actions, and Python-style vouching (as [ChatPlans]
 * does for chats) decides whether to trust it: every kind is from [KINDS]; every time is one the words say ([timesIn]); a
 * count he said ("two alarms") matches the count read; a title shares a word with the line unless it is an alarm. One
 * act that fails and the whole reading is dropped: the rules decide, as before. The model never picks the day: the rules
 * read it from his words, else the next time that clock comes round. Nothing leaves the phone.
 */
object BarPlan {
    private const val TAG = "jarvis.barplan"

    val KINDS = setOf("alarm", "reminder", "task", "event", "skip_classes", "fact", "note", "question", "doing", "film")

    /** How long he waits on the model before the rules decide. Measured on his phone 2026-11-04: ~17 s a line, 47 s with the load; a shorter wait lost the first line after an unload to the rules. */
    const val WAIT_MS = 90_000L

    @Serializable
    data class Act(val kind: String = "", val title: String = "", val time: String = "", val day: String = "")

    @Serializable
    data class Out(val actions: List<Act> = emptyList())

    /** One act, checked: its kind and title, its clock, and its day word when his line says that word. */
    data class Checked(val kind: String, val title: String, val time: LocalTime?, val day: String? = null)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    private val EXAMPLES =
        listOf(
            "put two alarms for morning, at 7:30 and at 8am" to """{"actions":[{"kind":"alarm","title":"Wake up","time":"07:30"},{"kind":"alarm","title":"Wake up","time":"08:00"}]}""",
            "remind me to call mum at 7pm and buy airtime tomorrow" to """{"actions":[{"kind":"reminder","title":"Call mum","time":"19:00"},{"kind":"task","title":"Buy airtime","day":"tomorrow"}]}""",
            "group meeting thursday 2pm at the library" to """{"actions":[{"kind":"event","title":"Group meeting at the library","time":"14:00","day":"thursday"}]}""",
            // Facts about his life (2026-11-04): reworded, the lines he really typed are in shared/evals/messages/bar_facts.jsonl.
            "the cafeteria shuts at 8pm" to """{"actions":[{"kind":"fact","title":"Cafeteria shuts at 8pm","time":"20:00"}]}""",
            "I never have lunch" to """{"actions":[{"kind":"fact","title":"Never has lunch"}]}""",
            "choir practice is on fridays" to """{"actions":[{"kind":"fact","title":"Choir practice on Fridays"}]}""",
            "remind me the form closes at 5pm" to """{"actions":[{"kind":"reminder","title":"Form closes","time":"17:00"}]}""",
            "how much did I spend this week" to """{"actions":[{"kind":"question","title":"How much did I spend this week"}]}""",
            // 2026-11-19: what he is doing now is not a task; a film he wants is not a task.
            "playing fifa with the guys" to """{"actions":[{"kind":"doing","title":"Playing fifa"}]}""",
            "I feel like watching something sad" to """{"actions":[{"kind":"film","title":"Watch something sad"}]}""",
            // 2026-11-24, the on-phone bench: a state with a place is still "doing"; asking for a film is "film", not a question;
            // a thing to do "when" something happens has no clock, so it is a task.
            "relaxing with friends at the hostel" to """{"actions":[{"kind":"doing","title":"Relaxing with friends"}]}""",
            "revising for 428 at hillside" to """{"actions":[{"kind":"doing","title":"Revising for 428"}]}""",
            "suggest a comedy for tonight" to """{"actions":[{"kind":"film","title":"Comedy for tonight"}]}""",
            "don't let me forget to pay rent when the loan comes" to """{"actions":[{"kind":"task","title":"Pay rent when the loan comes"}]}""",
        )

    fun system(): String =
        "You read one line Brian typed to his assistant Skye and list what he wants done. Answer with one JSON object only: " +
            "{\"actions\":[{\"kind\":one of ${KINDS.joinToString("|")},\"title\":2 to 6 words,\"time\":\"HH:MM\" 24-hour or \"\",\"day\":\"today\"," +
            "\"tomorrow\", a weekday or \"\"}]}. alarm = a wake-up alarm; reminder = ring at a time; task = something to do, no ring; " +
            "event = something happening at a time; skip_classes = he will not attend classes; fact = how his life or a place in it works: opening hours, habits, what he does and does not do, nothing to do and nothing to ring (a time in a fact is part of the fact, not an alarm); note = anything else to keep; question = he asks; doing = he is telling Skye what he is doing right now (gym, gaming, cooking, resting), not something to do later; film = he wants a film or series to watch now. " +
            "One action per thing he asked for. Use only times he wrote. Examples:\n" +
            EXAMPLES.joinToString("\n") { (t, a) -> "\"$t\" -> $a" }

    /** The first JSON object in a reply, read leniently; null when there is none or no action. */
    fun parse(raw: String): List<Act>? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.decodeFromString(Out.serializer(), raw.substring(start, end + 1)).actions }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private val TIME_12 = Regex("""\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm)\b""")
    private val TIME_24 = Regex("""\b([01]?\d|2[0-3])[:.]([0-5]\d)\b(?!\s*(?:am|pm))""")
    private val BARE_AT = Regex("""\b(?:at|by|for)\s+(1[0-2]|[1-9])\b(?![:./\d]|\s*(?:am|pm|min|mins|minutes|hours?|days?|weeks?|th|st|nd|rd))""")
    private val NOON = Regex("""\b(noon|midday|midnight)\b""")

    /** Every clock the line says, each reading it could have ("7:30" is 07:30 or 19:30; "at 6" is 06:00 or 18:00). */
    fun timesIn(text: String): Set<LocalTime> {
        val low = text.lowercase(Locale.ROOT)
        val out = mutableSetOf<LocalTime>()
        for (m in TIME_12.findAll(low)) {
            var h = m.groupValues[1].toInt()
            val min = m.groupValues[2].ifEmpty { "0" }.toInt()
            if (h !in 1..12 || min !in 0..59) continue
            if (m.groupValues[3] == "pm" && h < 12) h += 12
            if (m.groupValues[3] == "am" && h == 12) h = 0
            out += LocalTime.of(h, min)
        }
        for (m in TIME_24.findAll(low)) {
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            out += LocalTime.of(h, min)
            if (h in 1..11) out += LocalTime.of(h + 12, min)
        }
        for (m in BARE_AT.findAll(low)) {
            val h = m.groupValues[1].toInt()
            out += LocalTime.of(h % 12, 0)
            out += LocalTime.of(h % 12 + 12, 0)
        }
        NOON.findAll(low).forEach { out += if (it.groupValues[1] == "midnight") LocalTime.of(23, 59) else LocalTime.NOON }
        com.jarvis.app.brain.SwahiliTime.find(low)?.let { out += it.time }
        return out
    }

    private val COUNT = Regex("""\b(two|three|four|2|3|4)\s+(alarms|reminders|tasks)\b""")
    private val COUNTS = mapOf("two" to 2, "three" to 3, "four" to 4, "2" to 2, "3" to 3, "4" to 4)
    private val STOP = setOf("the", "a", "an", "to", "my", "me", "at", "on", "in", "for", "and", "of", "up", "is", "it", "be")

    private val CONDITION = Regex("""\b(when|once|after|before)\b""")
    private val EVENING = Regex("""\b(tonight|evening|night|usiku|jioni)\b""")

    /**
     * "call mum at 8 tonight and pray at 9": a bare morning hour on a line that says tonight or evening is the evening
     * one, when the line backs that reading too (2026-11-24 bench: the model wrote 09:00 for "pray at 9").
     */
    private fun evening(text: String, time: LocalTime?, said: Set<LocalTime>): LocalTime? {
        if (time == null || time.hour !in 1..11) return time
        if (!EVENING.containsMatchIn(text.lowercase(Locale.ROOT))) return time
        val pm = time.plusHours(12)
        return if (pm in said) pm else time
    }

    /** [acts] as the line backs them, or null when any one is not backed (the rules then decide). */
    fun vouch(text: String, acts: List<Act>): List<Checked>? {
        if (acts.isEmpty() || acts.size > 6) return null
        val said = timesIn(text)
        val words = text.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9']+""")).filter { it.length > 2 && it !in STOP }.toSet()
        val out = mutableListOf<Checked>()
        for (a in acts) {
            var kind = a.kind.trim().lowercase(Locale.ROOT)
            if (kind !in KINDS) return null
            val time = evening(text, a.time.trim().takeIf { it.isNotEmpty() }?.let { t -> runCatching { LocalTime.parse(if (t.length == 4) "0$t" else t) }.getOrNull() ?: return null }, said)
            // A clock he did not write is never acted on.
            if (time != null && time !in said) return null
            if (kind == "alarm" && time == null) return null
            // A reminder tied to something happening, not a clock, is a thing to do (2026-11-24 bench: "…when I get
            // paid"). With neither, the rules ask "When?".
            if (kind == "reminder" && time == null) {
                if (!CONDITION.containsMatchIn(text.lowercase(Locale.ROOT))) return null
                kind = "task"
            }
            val title = a.title.trim().take(60).ifEmpty { if (kind == "alarm") "Wake up" else return null }
            // A title from his words, not invented (an alarm is "Wake up" whatever he wrote).
            if (kind !in setOf("alarm", "question", "skip_classes", "doing", "film")) {
                val tw = title.lowercase(Locale.ROOT).split(Regex("""[^a-z0-9']+""")).filter { it.length > 2 && it !in STOP }
                if (tw.none { w -> words.any { it.startsWith(w.take(4)) } }) return null
            }
            out += Checked(kind, if (kind == "alarm") "Wake up" else title.replaceFirstChar { it.uppercase() }, time, dayWord(a.day, text))
        }
        // "two alarms": two read, or none trusted.
        COUNT.find(text.lowercase(Locale.ROOT))?.let { m ->
            val n = COUNTS.getValue(m.groupValues[1])
            val kind = m.groupValues[2].removeSuffix("s")
            if (out.count { it.kind == kind } != n) return null
        }
        return out.distinctBy { Triple(it.kind, it.title.lowercase(Locale.ROOT), it.time) }
    }

    /** The next [time] from [now]: today if it is still ahead, else tomorrow; on [date] when the words named one. */
    fun at(time: LocalTime, date: LocalDate?, now: ZonedDateTime): ZonedDateTime {
        if (date != null) return date.atTime(time).atZone(now.zone)
        val today = now.toLocalDate().atTime(time).atZone(now.zone)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }

    /** The model's reading of [text], or null (no model, too slow, nothing readable). */
    suspend fun read(model: OnPhoneModel, text: String, waitMs: Long = WAIT_MS): List<Act>? {
        if (!model.present) return null
        val started = System.currentTimeMillis()
        return withTimeoutOrNull(waitMs) {
            runCatching {
                val raw =
                    model.converse(ConversationConfig(systemInstruction = Contents.of(system()), samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0, seed = 1))) { convo ->
                        convo.sendMessage("\"${text.replace('\n', ' ').take(300)}\" ->", mapOf<String, Any>("enable_thinking" to false)).contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    }
                Log.i(TAG, "read in ${System.currentTimeMillis() - started} ms: ${raw.take(300)}")
                parse(raw)
            }.onFailure { Log.w(TAG, "the model could not read a typed line", it) }.getOrNull()
        }.also { if (it == null) Log.i(TAG, "no reading after ${System.currentTimeMillis() - started} ms: the rules decide") }
    }
}

/** The model's day for an act, kept only when [text] says it: "tomorrow" (or "kesho"), "today"/"tonight", or a weekday. */
internal fun dayWord(day: String, text: String): String? {
    val d = day.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() } ?: return null
    val low = text.lowercase(Locale.ROOT)
    return when {
        d == "tomorrow" && Regex("""\btomorrow\b|\bkesho\b|\btmrw\b""").containsMatchIn(low) -> "tomorrow"
        d == "today" && Regex("""\btoday\b|\btonight\b|\bleo\b""").containsMatchIn(low) -> "today"
        java.time.DayOfWeek.entries.any { it.name.lowercase() == d } && Regex("""\b${d.take(3)}""").containsMatchIn(low) -> d
        else -> null
    }
}

/** The date an act's [day] word means from [base] (his day: after midnight while still up, the evening before). */
internal fun dateOf(day: String?, base: LocalDate): LocalDate? =
    when (day) {
        null -> null
        "today" -> base
        "tomorrow" -> base.plusDays(1)
        else -> base.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.valueOf(day.uppercase(Locale.ROOT))))
    }
