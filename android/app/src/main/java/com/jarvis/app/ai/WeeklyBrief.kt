package com.jarvis.app.ai

import android.content.Context
import com.jarvis.app.JarvisApp
import com.jarvis.app.brain.JarvisContext
import com.jarvis.app.brain.WeeklyReview
import com.jarvis.app.ui.Headlines
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.first

/**
 * The weekly brief, on Saturday evening (2026-10-22, Brian: "then on Saturday evening also the weekly brief"). His
 * week runs Sunday to Saturday ([WeeklyReview.weekOf]), so on Saturday from [FROM_HOUR] the week is nearly done: what
 * the phone saw of it ([WeeklyReview.lines]) and what is ahead go to the P4, which writes them as J.A.R.V.I.S. and
 * vouches for every number on the Dell. Until Sunday ends it stays the week just gone. With the Dell off, the lines
 * themselves are the brief.
 */
object WeeklyBrief {
    const val FROM_HOUR = 18
    private const val PREFS = "jarvis_weekly_brief"

    /** Saturday evening, or Sunday: the weekly brief's time. */
    fun due(now: ZonedDateTime): Boolean = (now.dayOfWeek == DayOfWeek.SATURDAY && now.hour >= FROM_HOUR) || now.dayOfWeek == DayOfWeek.SUNDAY

    /** The Sunday that starts the week the brief is about: this one on Saturday, the one just gone on Sunday. */
    fun weekOf(now: ZonedDateTime): LocalDate = WeeklyReview.weekOf(now.toLocalDate()).let { if (now.dayOfWeek == DayOfWeek.SUNDAY) it.minusWeeks(1) else it }

    /** The week's lines and what is ahead: what the P4 may say, nothing more. */
    fun facts(ctx: JarvisContext): List<String> {
        val week = (if (ctx.now.dayOfWeek == DayOfWeek.SUNDAY) ctx.lastWeek else ctx.thisWeek) ?: return emptyList()
        val ahead = runCatching { WeeklyReview.ahead(Headlines.upcoming(ctx), ctx.now) }.getOrDefault(emptyList())
        return (WeeklyReview.lines(week) + ahead.take(4).map { "Ahead: $it" }).map { it.take(280) }
    }

    /** The P4's words for [week], if it wrote them for these [facts]. */
    fun written(context: Context, week: LocalDate, facts: List<String>): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("facts:$week", null) != facts.joinToString("\n")) return null
        return p.getString("text:$week", null)
    }

    /** Whether the P4 was asked for [week]'s brief on these facts (written or refused). */
    fun asked(context: Context, week: LocalDate, facts: List<String>): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("asked:$week", null) == facts.joinToString("\n")

    /** Asks the P4 for the week's brief. True when it wrote one; false leaves the lines as the brief. */
    suspend fun write(app: JarvisApp, ctx: JarvisContext): Boolean {
        val week = weekOf(ctx.now)
        val facts = facts(ctx)
        if (facts.isEmpty()) return false
        val c = app.container
        val token = c.settings.token.first().takeIf { it.isNotBlank() } ?: return false
        val out = c.api(c.settings.baseUrl.first()).writeBrief("Bearer $token", com.jarvis.app.data.remote.BriefIn("weekly", ctx.now.toLocalDate().toString(), facts))
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = facts.joinToString("\n")
        p.edit().putString("asked:$week", key).putString("note", out.why ?: "written by the P4").apply()
        val text = out.text?.let { BriefCheck.clean(it) }?.takeIf { it.isNotBlank() } ?: return false
        p.edit().putString("facts:$week", key).putString("text:$week", text).apply()
        return true
    }
}
