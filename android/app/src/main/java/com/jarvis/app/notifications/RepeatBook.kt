package com.jarvis.app.notifications

import android.content.Context
import com.jarvis.app.di.AppContainer
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Reminders and alarms that repeat (2026-10-11, Brian: "how do I even set recurring tasks, remove recurring
 * tasks … give him full control to the phone's alarm"). On the Dell not one of his reminders had ever
 * repeated; he set "Wake up" by hand day after day. A repeat lives here, on the phone, and only its next
 * time is armed as an ordinary alarm — so it rings with the Dell off, and a skipped day ("no alarm
 * tomorrow") stays skipped. The worker re-arms the next one each tick.
 */
object RepeatBook {
    @Serializable
    data class Repeat(
        val id: String,
        val title: String,
        /** ISO day numbers, 1 = Monday; empty is every day. */
        val days: List<Int>,
        val at: String,
        /** Dates skipped once ("no alarm tomorrow"), ISO. */
        val skip: List<String> = emptyList(),
    ) {
        fun time(): LocalTime = LocalTime.parse(at)

        fun dayset(): Set<DayOfWeek> = days.map { DayOfWeek.of(it) }.toSet()
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Repeat.serializer())

    private fun file(context: Context) = File(context.applicationContext.filesDir, "repeats.json")

    @Synchronized
    fun all(context: Context): List<Repeat> = runCatching { json.decodeFromString(serializer, file(context).readText()) }.getOrDefault(emptyList())

    @Synchronized
    private fun save(context: Context, list: List<Repeat>) = file(context).writeText(json.encodeToString(serializer, list))

    /** The next time [r] rings after [now], skipping the days he skipped. Pure. */
    fun next(r: Repeat, now: ZonedDateTime): ZonedDateTime? {
        val days = r.dayset()
        for (i in 0..14) {
            val day = now.toLocalDate().plusDays(i.toLong())
            if (days.isNotEmpty() && day.dayOfWeek !in days) continue
            if (day.toString() in r.skip) continue
            val at = day.atTime(r.time()).atZone(now.zone)
            if (at.isAfter(now)) return at
        }
        return null
    }

    fun add(context: Context, title: String, days: Set<DayOfWeek>, at: LocalTime): Repeat {
        val r = Repeat(UUID.randomUUID().toString(), title, days.map { it.value }.sorted(), "%02d:%02d".format(at.hour, at.minute))
        // The same thing at the same time replaces the old one: said twice is one repeat.
        save(context, all(context).filterNot { it.title.equals(title, ignoreCase = true) && it.at == r.at } + r)
        return r
    }

    /** Drop the repeats whose title holds [needle]; what was dropped. */
    fun remove(context: Context, needle: String): List<Repeat> {
        val n = needle.trim().lowercase(Locale.ROOT)
        if (n.isEmpty()) return emptyList()
        val (gone, kept) = all(context).partition { n in it.title.lowercase(Locale.ROOT) || (n in setOf("alarm", "wake up", "wake", "my alarm") && it.title == "Wake up") }
        if (gone.isNotEmpty()) save(context, kept)
        return gone
    }

    /** Skip one day of the repeats titled [title] ("no alarm tomorrow"). */
    fun skip(context: Context, title: String, day: LocalDate): Boolean {
        val list = all(context)
        if (list.none { it.title == title }) return false
        save(context, list.map { if (it.title == title) it.copy(skip = (it.skip + day.toString()).distinct().takeLast(30)) else it })
        return true
    }

    /** Each tick, and right after a change: the next time of each repeat is armed once. */
    suspend fun arm(container: AppContainer, context: Context, now: ZonedDateTime = ZonedDateTime.now()) {
        val upcoming = container.database.reminderDao().upcoming(now.toInstant().toEpochMilli()).filter { it.kind == "reminder" }
        for (r in all(context)) {
            val at = next(r, now) ?: continue
            val ms = at.toInstant().toEpochMilli()
            if (upcoming.any { it.title == r.title && kotlin.math.abs(it.fireAt - ms) < 60_000L }) continue
            LocalReminders.add(container, context, r.title, at)
        }
    }

    /** "Every weekday at 06:30 — Wake up", for his list. */
    fun said(r: Repeat): String = "${com.jarvis.app.capture.Bar.days(r.dayset()).replaceFirstChar { it.uppercase() }} at ${r.at} — ${r.title}"
}
