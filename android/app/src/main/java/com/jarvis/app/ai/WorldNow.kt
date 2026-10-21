package com.jarvis.app.ai

import android.content.Context
import com.jarvis.app.brain.ExamSeason
import com.jarvis.app.brain.KenyaHolidays
import com.jarvis.app.capture.CaptureParser
import com.jarvis.app.data.remote.WorldNewsOut
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * The world around his day (2026-10-20, Brian: "context awareness of the world, news and everything to help task
 * creation"): the date and what kind of day it is (a public holiday, exam season), and the Kenyan news the Dell found
 * could change his plans (strikes, transport, power, weather, health alerts …). Read by the model that reads his
 * messages, by the tasks that are made ([taskNote]), and by the morning brief. Facts only: the holidays are the
 * phone's own table, the headlines the feeds' own words.
 */
object WorldNow {
    private const val PREFS = "world_now"
    private const val KEEP_MS = 48 * 60 * 60_000L

    @Serializable
    data class News(val title: String, val kind: String, val at: Long? = null)

    private val json = Json { ignoreUnknownKeys = true }

    fun keep(context: Context, out: WorldNewsOut, now: Long = System.currentTimeMillis()) {
        val items = out.items.map { News(it.title.take(200), it.kind, it.at?.let { a -> runCatching { OffsetDateTime.parse(a).toInstant().toEpochMilli() }.getOrNull() }) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("news", json.encodeToString(ListSerializer(News.serializer()), items))
            .putLong("at", now)
            .apply()
    }

    /** The headlines of the last two days, newest first. */
    fun news(context: Context, now: Long = System.currentTimeMillis()): List<News> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("news", null) ?: return emptyList()
        val all = runCatching { json.decodeFromString(ListSerializer(News.serializer()), raw) }.getOrDefault(emptyList())
        return all.filter { it.at == null || now - it.at <= KEEP_MS }.sortedByDescending { it.at ?: 0L }
    }

    private fun day(d: LocalDate) = "${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${d.dayOfMonth} ${d.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${d.year}"

    /**
     * One or two lines a model reads before his message: today, a holiday today or tomorrow, exam season.
     * "Today is Tuesday 20 October 2026 (Mashujaa Day, a public holiday). CATs in 12 days."
     */
    fun context(today: LocalDate): String {
        val holiday = KenyaHolidays.on(today)
        val tomorrow = KenyaHolidays.on(today.plusDays(1))
        return buildString {
            append("Today is ${day(today)}")
            if (holiday != null) append(" (${holiday.name}, a public holiday)")
            append(".")
            if (tomorrow != null) append(" Tomorrow is ${tomorrow.name}, a public holiday.")
            ExamSeason.line(today)?.let { append(" ${it.replaceFirstChar { c -> c.uppercase() }}.") }
        }
    }

    private val OFFICE = Regex("""\b(bank|office|registry|finance|admin|kra|helb|ecitizen|huduma|fees|lecturer'?s? office|dean)\b""", RegexOption.IGNORE_CASE)

    /**
     * What the world says about a task when it is made: the day it names is a public holiday, or a weekend when an
     * office is involved. Null when the world has nothing to add.
     */
    fun taskNote(title: String, today: LocalDate, units: Set<String> = emptySet()): String? {
        val due = runCatching { CaptureParser.parse(title, today, units)?.date }.getOrNull() ?: return null
        if (due.isBefore(today)) return null
        val when_ = if (due == today) "today" else if (due == today.plusDays(1)) "tomorrow" else due.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        KenyaHolidays.on(due)?.let { return "${when_.replaceFirstChar { it.uppercase() }} is ${it.name}, a public holiday: offices and campus may be closed." }
        if (OFFICE.containsMatchIn(title) && (due.dayOfWeek == DayOfWeek.SATURDAY || due.dayOfWeek == DayOfWeek.SUNDAY)) {
            return "${when_.replaceFirstChar { it.uppercase() }} is a weekend: offices are usually closed."
        }
        return null
    }

    /** For the morning brief: up to two headlines that could change his day. */
    fun briefLine(news: List<News>): String? =
        news.take(2).takeIf { it.isNotEmpty() }?.joinToString(" ") { "${it.title.trimEnd('.')}." }?.let { "In the news: $it" }
}
